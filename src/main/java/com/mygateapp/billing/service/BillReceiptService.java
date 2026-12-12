package com.mygateapp.billing.service;

import com.mygateapp.billing.dto.BillingDtos;
import com.mygateapp.billing.entity.BillPayment;
import com.mygateapp.billing.entity.BillReceipt;
import com.mygateapp.billing.entity.MaintenanceBill;
import com.mygateapp.billing.repository.BillReceiptRepository;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import com.mygateapp.parking.service.ParkingSupport;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.society.entity.Society;
import com.mygateapp.society.repository.SocietyRepository;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Receipts of maintenance bill payments (V23). One per payment, numbered per society ({CODE}-MR-{year}-{n}), written
 * with the payment and never changed. Residents of the flat and the office (BILL_VIEW) read them, also as a PDF.
 */
@Service
public class BillReceiptService {

    static final String COUNTER = "MAINTENANCE_RECEIPT";

    private final BillReceiptRepository receipts;
    private final SocietyRepository societies;
    private final UserRepository users;
    private final ParkingSupport counters;
    private final AccessService access;
    private final Clock clock;

    public BillReceiptService(BillReceiptRepository receipts, SocietyRepository societies, UserRepository users,
                              ParkingSupport counters, AccessService access, Clock clock) {
        this.receipts = receipts;
        this.societies = societies;
        this.users = users;
        this.counters = counters;
        this.access = access;
        this.clock = clock;
    }

    /**
     * Writes the receipt of a payment just added to the bill. {@code payerUserId}: who paid online (null for the
     * office); {@code recordedBy}: the office user who recorded it (null online).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public BillReceipt issue(MaintenanceBill bill, BillPayment payment, UUID payerUserId, UUID recordedBy) {
        Society society = societies.findById(bill.getSocietyId())
                .orElseThrow(() -> new ApiException(ErrorCode.SOCIETY_NOT_FOUND));
        int year = payment.getPaidAt().atZone(society.zoneId()).getYear();
        BillReceipt receipt = new BillReceipt();
        receipt.setSocietyId(bill.getSocietyId());
        receipt.setPaymentId(payment.getId());
        receipt.setBillId(bill.getId());
        receipt.setFlatId(bill.getFlat().getId());
        receipt.setReceiptNumber(society.getCode() + "-MR-" + year + "-" + counters.nextNumber(bill.getSocietyId(), COUNTER));
        receipt.setIssuedAt(clock.instant());
        receipt.setSocietyName(society.getName());
        receipt.setSocietyAddress(limit(address(society), 400));
        receipt.setFlatLabel(limit(bill.getFlat().toRef().label(), 80));
        receipt.setPayerName(name(payerUserId));
        receipt.setBillNumber(bill.getBillNumber());
        receipt.setBillPeriod(bill.getPeriod());
        receipt.setAmount(payment.getAmount());
        receipt.setCurrency(bill.getCurrency());
        receipt.setMethod(payment.getMethod());
        receipt.setReference(payment.getReference());
        receipt.setPaidAt(payment.getPaidAt());
        receipt.setBillTotal(bill.getTotal());
        receipt.setBalanceAfter(bill.balance().max(java.math.BigDecimal.ZERO));
        receipt.setReceivedByName(name(recordedBy));
        return receipts.save(receipt);
    }

    @Transactional(readOnly = true)
    public BillingDtos.ReceiptResponse get(UUID id) {
        return toResponse(readable(id));
    }

    /** The receipt as a PDF, and a file name for it. */
    public record Pdf(String fileName, byte[] content) {
    }

    @Transactional(readOnly = true)
    public Pdf pdf(UUID id) {
        BillReceipt receipt = readable(id);
        Society society = societies.findById(receipt.getSocietyId())
                .orElseThrow(() -> new ApiException(ErrorCode.SOCIETY_NOT_FOUND));
        return new Pdf(receipt.getReceiptNumber().replaceAll("[^A-Za-z0-9_-]", "_") + ".pdf",
                BillReceiptPdf.render(receipt, society.zoneId()));
    }

    // ------------------------------------------------------------------ helpers

    /** Residents of the receipt's flat (BILL_VIEW_OWN) and the office (BILL_VIEW). */
    private BillReceipt readable(UUID id) {
        BillReceipt receipt = receipts.findById(id).orElseThrow(() -> new ApiException(ErrorCode.BILL_RECEIPT_NOT_FOUND));
        access.ensureInScope(receipt.getSocietyId(), ErrorCode.BILL_RECEIPT_NOT_FOUND);
        if (!access.hasPermission(receipt.getSocietyId(), Permission.BILL_VIEW)) {
            if (!access.isResidentOf(receipt.getFlatId())) {
                throw new ApiException(ErrorCode.ACCESS_DENIED, "This receipt belongs to another flat.");
            }
            access.requireResidentFlat(receipt.getFlatId(), Permission.BILL_VIEW_OWN);
        }
        return receipt;
    }

    static BillingDtos.ReceiptResponse toResponse(BillReceipt r) {
        String currency = r.getCurrency();
        return new BillingDtos.ReceiptResponse(r.getId(), r.getReceiptNumber(), r.getIssuedAt(), r.getSocietyName(),
                r.getSocietyAddress(), r.getFlatId(), r.getFlatLabel(), r.getPayerName(), r.getBillId(), r.getBillNumber(),
                r.getBillPeriod(), Money.of(r.getAmount(), currency), r.getMethod(), r.getReference(), r.getPaidAt(),
                Money.of(r.getBillTotal(), currency), Money.of(r.getBalanceAfter(), currency), r.getReceivedByName());
    }

    private String name(UUID userId) {
        return userId == null ? null : users.findById(userId).map(User::displayName).map(n -> limit(n, 80)).orElse(null);
    }

    private static String address(Society s) {
        String statePin = Stream.of(s.getState(), s.getPinCode()).filter(Objects::nonNull).collect(Collectors.joining(" "));
        return Stream.of(s.getAddressLine1(), s.getAddressLine2(), s.getCity(), statePin)
                .filter(part -> part != null && !part.isBlank()).collect(Collectors.joining(", "));
    }

    private static String limit(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
