package com.mygateapp.billing.service;

import com.mygateapp.billing.dto.BillingDtos;
import com.mygateapp.billing.entity.BillPayment;
import com.mygateapp.billing.entity.BillReceipt;
import com.mygateapp.billing.repository.BillPaymentRepository;
import com.mygateapp.billing.repository.BillReceiptRepository;
import com.mygateapp.common.Ids;
import com.mygateapp.common.Pages;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.exception.ApiException;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.society.entity.Society;
import com.mygateapp.society.repository.SocietyRepository;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only views of maintenance billing (V23): payment history (residents: their flats; office: every flat), and for
 * the office (BILL_VIEW) the outstanding dues per flat and the reconciliation of a period.
 */
@Service
public class BillingReportService {

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");
    private static final int MAX_RANGE_DAYS = 366;
    private static final int MAX_MISMATCHES = 200;

    private final BillPaymentRepository payments;
    private final BillReceiptRepository receipts;
    private final SocietyRepository societies;
    private final AccessService access;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public BillingReportService(BillPaymentRepository payments, BillReceiptRepository receipts,
                                SocietyRepository societies, AccessService access, JdbcTemplate jdbc, Clock clock) {
        this.payments = payments;
        this.receipts = receipts;
        this.societies = societies;
        this.access = access;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ payment history

    /** Payments, newest first, optionally between two days (society time, both included) and of one method. */
    @Transactional(readOnly = true)
    public PageResponse<BillingDtos.PaymentHistoryItem> payments(LocalDate from, LocalDate to, BillPayment.Method method,
                                                                 Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        Collection<UUID> flatIds = null;
        if (!access.hasPermission(societyId, Permission.BILL_VIEW)) {
            access.require(societyId, Permission.BILL_VIEW_OWN);
            flatIds = access.access().flatIdsIn(societyId);
        }
        ZoneId zone = zone(societyId);
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.field("from", "The start date must be on or before the end date");
        }
        Instant fromInstant = from == null ? Instant.EPOCH : from.atStartOfDay(zone).toInstant();
        Instant toInstant = to == null ? Instant.parse("9999-01-01T00:00:00Z") : to.plusDays(1).atStartOfDay(zone).toInstant();
        Pageable pageable = Pages.of(page, size);
        Page<BillPayment> result = payments.history(societyId, flatIds != null, Ids.orNil(flatIds), fromInstant, toInstant,
                method == null, method == null ? BillPayment.Method.UPI : method, pageable);
        Map<UUID, BillReceipt> byPayment = receipts.findByPaymentIdIn(
                        Ids.orNil(result.getContent().stream().map(BillPayment::getId).toList())).stream()
                .collect(Collectors.toMap(BillReceipt::getPaymentId, Function.identity()));
        return PageResponse.of(result, p -> {
            BillReceipt receipt = byPayment.get(p.getId());
            String currency = p.getBill().getCurrency();
            return new BillingDtos.PaymentHistoryItem(p.getId(), p.getBill().getId(), p.getBill().getBillNumber(),
                    p.getBill().getPeriod(), p.getBill().getFlat().toRef(), Money.of(p.getAmount(), currency),
                    p.getPaidAt(), p.getMethod(), p.getReference(), receipt == null ? null : receipt.getId(),
                    receipt == null ? null : receipt.getReceiptNumber());
        });
    }

    // ------------------------------------------------------------------ dues

    /** Office: unsettled bills per flat, largest outstanding first, with the society's totals. */
    @Transactional(readOnly = true)
    public BillingDtos.DuesResponse dues(UUID towerId, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.BILL_VIEW);
        LocalDate today = clock.instant().atZone(zone(societyId)).toLocalDate();
        Pageable pageable = Pages.of(page, size);
        String towerFilter = towerId == null ? "" : " AND f.tower_id = ?";
        List<Object> args = new ArrayList<>(List.of(today, societyId));
        if (towerId != null) {
            args.add(towerId);
        }
        String perFlat = """
                SELECT b.flat_id, COUNT(*) AS bills, SUM(b.total - b.paid) AS outstanding,
                       SUM(CASE WHEN b.due_date < ? THEN b.total - b.paid ELSE 0 END) AS overdue,
                       COALESCE(SUM(fees.amount), 0) AS late_fees, MIN(b.due_date) AS oldest
                FROM maintenance_bills b
                JOIN flats f ON f.id = b.flat_id
                LEFT JOIN (SELECT bill_id, SUM(amount) AS amount FROM maintenance_bill_late_fees
                           WHERE status = 'ACTIVE' GROUP BY bill_id) fees ON fees.bill_id = b.id
                WHERE b.society_id = ? AND b.status IN ('UNPAID', 'PARTIALLY_PAID')""" + towerFilter + """

                GROUP BY b.flat_id""";

        Map<String, Object> totals = jdbc.queryForMap("SELECT COUNT(*) AS flats, COALESCE(SUM(outstanding), 0) AS outstanding,"
                + " COALESCE(SUM(overdue), 0) AS overdue, COALESCE(SUM(late_fees), 0) AS late_fees FROM (" + perFlat + ") d",
                args.toArray());

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageable.getPageSize());
        pageArgs.add(pageable.getOffset());
        List<BillingDtos.FlatDues> rows = jdbc.query("""
                SELECT d.*, t.code AS tower_code, w.name AS wing_name, f.flat_number
                FROM (""" + perFlat + """
                ) d
                JOIN flats f ON f.id = d.flat_id
                JOIN towers t ON t.id = f.tower_id
                LEFT JOIN wings w ON w.id = f.wing_id
                ORDER BY d.outstanding DESC, t.code, f.flat_number
                LIMIT ? OFFSET ?
                """, (rs, i) -> new BillingDtos.FlatDues(
                Refs.FlatRef.of(rs.getObject("flat_id", UUID.class), rs.getString("tower_code"), rs.getString("wing_name"),
                        rs.getString("flat_number")),
                rs.getLong("bills"), inr(rs.getBigDecimal("outstanding")), inr(rs.getBigDecimal("overdue")),
                inr(rs.getBigDecimal("late_fees")), rs.getObject("oldest", LocalDate.class)), pageArgs.toArray());

        long flats = ((Number) totals.get("flats")).longValue();
        return new BillingDtos.DuesResponse(inr((BigDecimal) totals.get("outstanding")), inr((BigDecimal) totals.get("overdue")),
                inr((BigDecimal) totals.get("late_fees")), flats,
                PageResponse.of(rows, pageable.getPageNumber(), pageable.getPageSize(), flats));
    }

    // ------------------------------------------------------------------ reconciliation

    /**
     * Office: a period of maintenance billing (default: this month so far): bills issued, late fees, waivers, money
     * collected per method, online payments as the provider confirmed them, and what does not match.
     */
    @Transactional(readOnly = true)
    public BillingDtos.ReconciliationResponse reconciliation(LocalDate from, LocalDate to) {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.BILL_VIEW);
        ZoneId zone = zone(societyId);
        LocalDate today = clock.instant().atZone(zone).toLocalDate();
        LocalDate start = from == null ? today.withDayOfMonth(1) : from;
        LocalDate end = to == null ? today : to;
        if (start.isAfter(end)) {
            throw ApiException.field("from", "The start date must be on or before the end date");
        }
        if (ChronoUnit.DAYS.between(start, end) >= MAX_RANGE_DAYS) {
            throw ApiException.field("to", "Choose a period of at most " + MAX_RANGE_DAYS + " days");
        }
        OffsetDateTime fromTs = start.atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC);
        OffsetDateTime toTs = end.plusDays(1).atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC);

        Map<String, Object> issued = jdbc.queryForMap("""
                SELECT COUNT(DISTINCT b.id) AS bills, COALESCE(SUM(l.amount), 0) AS billed
                FROM maintenance_bills b
                LEFT JOIN maintenance_bill_lines l ON l.bill_id = b.id AND l.kind = 'CHARGE'
                WHERE b.society_id = ? AND b.issued_at >= ? AND b.issued_at < ?
                """, societyId, fromTs, toTs);
        BigDecimal feesCharged = jdbc.queryForObject("""
                SELECT COALESCE(SUM(amount), 0) FROM maintenance_bill_late_fees
                WHERE society_id = ? AND charged_on BETWEEN ? AND ?
                """, BigDecimal.class, societyId, start, end);
        BigDecimal feesWaived = jdbc.queryForObject("""
                SELECT COALESCE(SUM(amount), 0) FROM maintenance_bill_late_fees
                WHERE society_id = ? AND status = 'WAIVED' AND waived_at >= ? AND waived_at < ?
                """, BigDecimal.class, societyId, fromTs, toTs);
        // A waived bill cannot change any more, so its last update is the waiver.
        Map<String, Object> waived = jdbc.queryForMap("""
                SELECT COUNT(*) AS bills, COALESCE(SUM(total - paid), 0) AS amount FROM maintenance_bills
                WHERE society_id = ? AND status = 'WAIVED' AND updated_at >= ? AND updated_at < ?
                """, societyId, fromTs, toTs);

        List<BillingDtos.MethodTotal> collected = jdbc.query("""
                SELECT method, COUNT(*) AS payments, SUM(amount) AS amount FROM maintenance_bill_payments
                WHERE society_id = ? AND paid_at >= ? AND paid_at < ?
                GROUP BY method ORDER BY method
                """, (rs, i) -> new BillingDtos.MethodTotal(BillPayment.Method.valueOf(rs.getString("method")),
                rs.getLong("payments"), inr(rs.getBigDecimal("amount"))), societyId, fromTs, toTs);
        BigDecimal collectedTotal = collected.stream().map(m -> new BigDecimal(m.amount().amount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BillingDtos.OnlineTotals online = jdbc.queryForObject("""
                SELECT COUNT(*) AS paid_orders, COALESCE(SUM(amount), 0) AS paid_amount,
                       COUNT(*) FILTER (WHERE settlement = 'APPLIED') AS applied,
                       COALESCE(SUM(amount) FILTER (WHERE settlement = 'APPLIED'), 0) AS applied_amount,
                       COUNT(*) FILTER (WHERE settlement = 'NEEDS_REFUND' AND status = 'PAID') AS needs_refund,
                       COALESCE(SUM(amount) FILTER (WHERE settlement = 'NEEDS_REFUND' AND status = 'PAID'), 0)
                           AS needs_refund_amount,
                       COUNT(*) FILTER (WHERE status IN ('REFUND_PENDING', 'REFUNDED')) AS refunded,
                       COALESCE(SUM(COALESCE(refunded_amount, amount)) FILTER (WHERE status IN ('REFUND_PENDING', 'REFUNDED')), 0)
                           AS refunded_amount
                FROM online_payment_orders
                WHERE society_id = ? AND purpose = 'MAINTENANCE_BILL' AND status IN ('PAID', 'REFUND_PENDING', 'REFUNDED')
                  AND paid_at >= ? AND paid_at < ?
                """, (rs, i) -> new BillingDtos.OnlineTotals(rs.getLong("paid_orders"), inr(rs.getBigDecimal("paid_amount")),
                rs.getLong("applied"), inr(rs.getBigDecimal("applied_amount")), rs.getLong("needs_refund"),
                inr(rs.getBigDecimal("needs_refund_amount")), rs.getLong("refunded"),
                inr(rs.getBigDecimal("refunded_amount"))), societyId, fromTs, toTs);

        List<BillingDtos.Mismatch> mismatches = jdbc.query("""
                (SELECT 'ORDER_NOT_RECORDED' AS type, o.provider_payment_id AS reference, o.amount, o.paid_at,
                        o.id AS order_id, NULL::uuid AS payment_id, o.target_id AS bill_id
                 FROM online_payment_orders o
                 WHERE o.society_id = ? AND o.purpose = 'MAINTENANCE_BILL' AND o.settlement = 'APPLIED'
                   AND o.paid_at >= ? AND o.paid_at < ?
                   AND NOT EXISTS (SELECT 1 FROM maintenance_bill_payments p
                                   WHERE p.bill_id = o.target_id AND p.method = 'ONLINE'
                                     AND p.reference = LEFT(o.provider_payment_id, 60)))
                UNION ALL
                (SELECT 'PAYMENT_WITHOUT_ORDER', p.reference, p.amount, p.paid_at, NULL::uuid, p.id, p.bill_id
                 FROM maintenance_bill_payments p
                 WHERE p.society_id = ? AND p.method = 'ONLINE' AND p.paid_at >= ? AND p.paid_at < ?
                   AND NOT EXISTS (SELECT 1 FROM online_payment_orders o
                                   WHERE o.purpose = 'MAINTENANCE_BILL' AND o.target_id = p.bill_id
                                     AND o.settlement = 'APPLIED' AND LEFT(o.provider_payment_id, 60) = p.reference))
                UNION ALL
                (SELECT 'NEEDS_REFUND', o.provider_payment_id, o.amount, o.paid_at, o.id, NULL::uuid, o.target_id
                 FROM online_payment_orders o
                 WHERE o.society_id = ? AND o.purpose = 'MAINTENANCE_BILL' AND o.settlement = 'NEEDS_REFUND'
                   AND o.status = 'PAID' AND o.paid_at >= ? AND o.paid_at < ?)
                ORDER BY paid_at, type
                LIMIT ?
                """, (rs, i) -> mismatch(rs), societyId, fromTs, toTs, societyId, fromTs, toTs, societyId, fromTs, toTs,
                MAX_MISMATCHES);

        return new BillingDtos.ReconciliationResponse(start, end, ((Number) issued.get("bills")).longValue(),
                inr((BigDecimal) issued.get("billed")), inr(feesCharged), inr(feesWaived),
                ((Number) waived.get("bills")).longValue(), inr((BigDecimal) waived.get("amount")), collected,
                inr(collectedTotal), online, mismatches);
    }

    private static BillingDtos.Mismatch mismatch(ResultSet rs) throws SQLException {
        OffsetDateTime paidAt = rs.getObject("paid_at", OffsetDateTime.class);
        return new BillingDtos.Mismatch(rs.getString("type"), rs.getString("reference"), inr(rs.getBigDecimal("amount")),
                paidAt == null ? null : paidAt.toInstant(), rs.getObject("order_id", UUID.class),
                rs.getObject("payment_id", UUID.class), rs.getObject("bill_id", UUID.class));
    }

    private static Money inr(BigDecimal amount) {
        return Money.of(amount == null ? BigDecimal.ZERO : amount, "INR");
    }

    private ZoneId zone(UUID societyId) {
        return societies.findById(societyId).map(Society::zoneId).orElse(DEFAULT_ZONE);
    }
}
