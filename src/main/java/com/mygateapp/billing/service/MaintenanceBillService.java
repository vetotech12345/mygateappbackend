package com.mygateapp.billing.service;

import com.mygateapp.billing.dto.BillDtos;
import com.mygateapp.billing.entity.BillPayment;
import com.mygateapp.billing.entity.MaintenanceBill;
import com.mygateapp.billing.repository.BillPaymentRepository;
import com.mygateapp.billing.repository.MaintenanceBillRepository;
import com.mygateapp.common.Ids;
import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.flats.service.FlatService;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.society.entity.Society;
import com.mygateapp.society.repository.SocietyRepository;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Maintenance bills. Residents read the bills of their flats (the app is read-only); the society office sees every
 * flat's bills (BILL_VIEW), issues bills (BILL_CREATE), records payments (BILL_PAYMENT_RECORD) and waives bills
 * (BILL_WAIVE, a financial approval). Contract: Flutter
 * {@code docs/AMENITY_BILLING_API.md} "Maintenance bills".
 */
@Service
public class MaintenanceBillService {

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");
    private static final Locale INDIA = Locale.forLanguageTag("en-IN");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter PERIOD_CODE = DateTimeFormatter.ofPattern("yyyy-MM", Locale.ENGLISH);
    private static final DateTimeFormatter DUE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    /** A payment may be dated a little ahead of the server clock (phone clocks drift). */
    private static final Duration FUTURE_TOLERANCE = Duration.ofMinutes(5);

    private final MaintenanceBillRepository bills;
    private final BillPaymentRepository payments;
    private final FlatService flats;
    private final FlatMembershipRepository flatMemberships;
    private final SocietyRepository societies;
    private final NotificationService notifications;
    private final AccessService access;
    private final Clock clock;

    public MaintenanceBillService(MaintenanceBillRepository bills, BillPaymentRepository payments, FlatService flats,
                                  FlatMembershipRepository flatMemberships, SocietyRepository societies,
                                  NotificationService notifications, AccessService access, Clock clock) {
        this.bills = bills;
        this.payments = payments;
        this.flats = flats;
        this.flatMemberships = flatMemberships;
        this.societies = societies;
        this.notifications = notifications;
        this.access = access;
        this.clock = clock;
    }

    /** The caller's flats in the current society: outstanding balance, overdue bills and the next due date. */
    @Transactional(readOnly = true)
    public BillDtos.SummaryResponse summary() {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.BILL_VIEW_OWN);
        Collection<UUID> flatIds = Ids.orNil(access.access().flatIdsIn(societyId));
        LocalDate today = clock.instant().atZone(zone(societyId)).toLocalDate();
        return new BillDtos.SummaryResponse(Money.of(bills.sumOutstanding(societyId, flatIds), "INR"),
                bills.countOverdue(societyId, flatIds, today), bills.nextDueDate(societyId, flatIds, today));
    }

    @Transactional(readOnly = true)
    public PageResponse<BillDtos.BillResponse> list(BillDtos.BillScope scope, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        Collection<UUID> flatIds = visibleFlats(societyId);
        boolean restrict = flatIds != null;
        Page<MaintenanceBill> result = scope == BillDtos.BillScope.PAID
                ? bills.findSettled(societyId, restrict, Ids.orNil(flatIds), Pages.of(page, size))
                : bills.findDue(societyId, restrict, Ids.orNil(flatIds), Pages.of(page, size));
        return PageResponse.of(result, MaintenanceBillService::toResponse);
    }

    @Transactional(readOnly = true)
    public BillDtos.BillResponse get(UUID id) {
        MaintenanceBill bill = bills.findById(id).orElseThrow(() -> new ApiException(ErrorCode.BILL_NOT_FOUND));
        access.ensureInScope(bill.getSocietyId(), ErrorCode.BILL_NOT_FOUND);
        if (!access.hasPermission(bill.getSocietyId(), Permission.BILL_VIEW)) {
            if (!access.isResidentOf(bill.getFlat().getId())) {
                throw new ApiException(ErrorCode.ACCESS_DENIED, "This bill belongs to another flat.");
            }
            access.requireResidentFlat(bill.getFlat().getId(), Permission.BILL_VIEW_OWN);
        }
        return toResponse(bill);
    }

    /** Society office: issue the month's bill to a flat. Tells the flat (MAINTENANCE_BILL). */
    @Transactional
    public BillDtos.BillResponse issue(BillDtos.IssueBillRequest request) {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.BILL_CREATE);
        Flat flat = flats.requireFlat(request.flatId());
        if (!flat.getSocietyId().equals(societyId)) {
            throw new ApiException(ErrorCode.FLAT_NOT_FOUND);
        }
        if (request.period().getDayOfMonth() != 1) {
            throw ApiException.field("period", "Use the first day of the billing month, e.g. 2026-11-01");
        }
        if (request.dueDate().isBefore(request.period())) {
            throw ApiException.field("dueDate", "The due date cannot be before the billing month");
        }
        BigDecimal total = request.lines().stream().map(BillDtos.LineRequest::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() <= 0) {
            throw ApiException.field("lines", "The bill total must be more than zero");
        }
        if (bills.existsByFlatIdAndPeriod(flat.getId(), request.period())) {
            throw new ApiException(ErrorCode.BILL_ALREADY_ISSUED, "A bill for " + MONTH.format(request.period())
                    + " has already been issued to " + flat.toRef().label() + ".");
        }
        Society society = societies.findById(societyId).orElseThrow(() -> new ApiException(ErrorCode.SOCIETY_NOT_FOUND));

        MaintenanceBill bill = new MaintenanceBill();
        bill.setSocietyId(societyId);
        bill.setFlat(flat);
        bill.setBillNumber(society.getCode() + "/" + PERIOD_CODE.format(request.period()) + "/" + flat.toRef().label());
        bill.setPeriod(request.period());
        bill.setIssuedAt(clock.instant());
        bill.setDueDate(request.dueDate());
        request.lines().forEach(l -> bill.getLines().add(new MaintenanceBill.Line(l.label().trim(), Money.scale(l.amount()))));
        bill.setTotal(Money.scale(total));
        bill.setStatus(MaintenanceBill.Status.UNPAID);
        bill.setNote(Strings.trimToNull(request.note()));
        bill.setCreatedBy(access.currentUserId());
        bills.saveAndFlush(bill);

        notifications.notifyUsers(flatMemberships.findActiveResidentUserIds(List.of(flat.getId())), societyId,
                NotificationType.MAINTENANCE_BILL, "Maintenance bill for " + MONTH.format(bill.getPeriod()),
                rupees(bill.getTotal()) + " due by " + DUE.format(bill.getDueDate()) + ".",
                Notification.ReferenceType.MAINTENANCE_BILL, bill.getId());
        return toResponse(bill);
    }

    /** Society office: record a payment (up to the balance). The bill becomes PARTIALLY_PAID or PAID. */
    @Transactional
    public BillDtos.BillResponse recordPayment(UUID id, BillDtos.RecordPaymentRequest request) {
        MaintenanceBill bill = lockForOffice(id, Permission.BILL_PAYMENT_RECORD);
        BigDecimal amount = Money.scale(request.amount());
        if (amount.compareTo(bill.balance()) > 0) {
            throw ApiException.field("amount", "The amount is more than the balance of " + rupees(bill.balance()) + ".");
        }
        Instant now = clock.instant();
        Instant paidAt = request.paidAt() == null ? now : request.paidAt();
        if (paidAt.isAfter(now.plus(FUTURE_TOLERANCE))) {
            throw ApiException.field("paidAt", "The payment date cannot be in the future");
        }
        BillPayment payment = new BillPayment();
        payment.setBill(bill);
        payment.setSocietyId(bill.getSocietyId());
        payment.setAmount(amount);
        payment.setPaidAt(paidAt);
        payment.setMethod(request.method());
        payment.setReference(Strings.trimToNull(request.reference()));
        payment.setRecordedBy(access.currentUserId());
        payment.setCreatedAt(now);
        payments.save(payment);
        bill.addPayment(payment);
        bills.flush();
        return toResponse(bill);
    }

    /** Society office: waive what is left of the bill. A financial approval (BILL_WAIVE), not bookkeeping. */
    @Transactional
    public BillDtos.BillResponse waive(UUID id, BillDtos.WaiveRequest request) {
        MaintenanceBill bill = lockForOffice(id, Permission.BILL_WAIVE);
        bill.setStatus(MaintenanceBill.Status.WAIVED);
        String note = request == null ? null : Strings.trimToNull(request.note());
        if (note != null) {
            bill.setNote(note);
        }
        bills.flush();
        return toResponse(bill);
    }

    // ----------------------------------------------------------- online payment

    /** What an online payment of a bill would charge: always the whole balance, computed here. */
    public record OnlineCharge(UUID societyId, UUID flatId, BigDecimal amount, String currency, String description) {
    }

    /**
     * A resident of the bill's flat starts paying it online. Only residents of that flat may (BILL_VIEW_OWN); the
     * office records offline payments instead. Refused for settled bills.
     */
    @Transactional(readOnly = true)
    public OnlineCharge onlineCharge(UUID billId) {
        MaintenanceBill bill = bills.findById(billId).orElseThrow(() -> new ApiException(ErrorCode.BILL_NOT_FOUND));
        access.ensureInScope(bill.getSocietyId(), ErrorCode.BILL_NOT_FOUND);
        if (!access.isResidentOf(bill.getFlat().getId())) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "Only a resident of this flat can pay its bill online.");
        }
        access.requireResidentFlat(bill.getFlat().getId(), Permission.BILL_VIEW_OWN);
        if (bill.getStatus().settled() || bill.balance().signum() <= 0) {
            throw new ApiException(ErrorCode.BILL_SETTLED, bill.getStatus() == MaintenanceBill.Status.WAIVED
                    ? "This bill has been waived." : "This bill is already paid in full.");
        }
        return new OnlineCharge(bill.getSocietyId(), bill.getFlat().getId(), bill.balance(), bill.getCurrency(),
                "Maintenance " + MONTH.format(bill.getPeriod()) + " · " + bill.getFlat().toRef().label());
    }

    /**
     * Applies an online payment the provider confirmed (verified server-side). Returns false, changing nothing, when
     * the bill was settled meanwhile or the amount is now more than the balance: the money then needs a refund.
     * No caller permission is checked: the verified provider confirmation is the authority.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean settleOnline(UUID billId, BigDecimal amount, String providerPaymentId, Instant paidAt) {
        MaintenanceBill bill = bills.findByIdForUpdate(billId).orElse(null);
        if (bill == null || bill.getStatus().settled() || Money.scale(amount).compareTo(bill.balance()) > 0) {
            return false;
        }
        BillPayment payment = new BillPayment();
        payment.setBill(bill);
        payment.setSocietyId(bill.getSocietyId());
        payment.setAmount(Money.scale(amount));
        payment.setPaidAt(paidAt);
        payment.setMethod(BillPayment.Method.ONLINE);
        payment.setReference(providerPaymentId.length() <= 60 ? providerPaymentId : providerPaymentId.substring(0, 60));
        payment.setRecordedBy(null);
        payment.setCreatedAt(clock.instant());
        payments.save(payment);
        bill.addPayment(payment);
        bills.flush();
        notifications.notifyUsers(flatMemberships.findActiveResidentUserIds(List.of(bill.getFlat().getId())),
                bill.getSocietyId(), NotificationType.MAINTENANCE_BILL, "Payment received",
                rupees(payment.getAmount()) + " received online for " + MONTH.format(bill.getPeriod()) + ".",
                Notification.ReferenceType.MAINTENANCE_BILL, bill.getId());
        return true;
    }

    // ------------------------------------------------------------------ helpers

    /** Null for the society office (every flat), else the caller's flats in the society. */
    private Collection<UUID> visibleFlats(UUID societyId) {
        if (access.hasPermission(societyId, Permission.BILL_VIEW)) {
            return null;
        }
        access.require(societyId, Permission.BILL_VIEW_OWN);
        return access.access().flatIdsIn(societyId);
    }

    private MaintenanceBill lockForOffice(UUID id, Permission permission) {
        MaintenanceBill bill = bills.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.BILL_NOT_FOUND));
        access.ensureInScope(bill.getSocietyId(), ErrorCode.BILL_NOT_FOUND);
        access.require(bill.getSocietyId(), permission);
        if (bill.getStatus().settled()) {
            throw new ApiException(ErrorCode.BILL_SETTLED, bill.getStatus() == MaintenanceBill.Status.PAID
                    ? "This bill is already paid in full." : "This bill has been waived.");
        }
        return bill;
    }

    private ZoneId zone(UUID societyId) {
        return societies.findById(societyId).map(Society::zoneId).orElse(DEFAULT_ZONE);
    }

    /** "₹4,250.00", Indian digit grouping. */
    static String rupees(BigDecimal amount) {
        NumberFormat format = NumberFormat.getNumberInstance(INDIA);
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        return "₹" + format.format(amount);
    }

    private static BillDtos.BillResponse toResponse(MaintenanceBill b) {
        String currency = b.getCurrency();
        return new BillDtos.BillResponse(b.getId(), b.getBillNumber(), b.getFlat().toRef(), b.getPeriod(), b.getIssuedAt(),
                b.getDueDate(),
                b.getLines().stream().map(l -> new BillDtos.BillLine(l.getLabel(), Money.of(l.getAmount(), currency))).toList(),
                Money.of(b.getTotal(), currency), Money.of(b.getPaid(), currency), b.getStatus(), b.getNote(),
                b.getPayments().stream().map(p -> new BillDtos.PaymentResponse(p.getId(), Money.of(p.getAmount(), currency),
                        p.getPaidAt(), p.getMethod(), p.getReference())).toList());
    }
}
