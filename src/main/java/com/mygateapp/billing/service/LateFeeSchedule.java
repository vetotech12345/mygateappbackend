package com.mygateapp.billing.service;

import com.mygateapp.billing.entity.BillLateFee;
import com.mygateapp.billing.entity.BillingSettings;
import com.mygateapp.billing.entity.MaintenanceBill;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * When and how much late fee a bill is charged under a society's policy (pure rules, no I/O).
 *
 * <ul>
 *   <li>Only unsettled bills due on or after the policy's effective date are charged.</li>
 *   <li>Charge 1 falls on the day after the grace period: due date (or the issue day, for a bill issued after its due
 *       date) + grace days + 1. Monthly policies charge again on the same day of each following month (charge n =
 *       charge 1 + n - 1 months, end of month clamped).</li>
 *   <li>A charge the job missed for more than {@link #CATCH_UP_DAYS} days is skipped, never charged in a burst.</li>
 *   <li>Flat fee: the policy amount. Percentage: of the unpaid charges (payments count towards the charges first, so
 *       there is no late fee on late fees). Nothing is charged once the charges are paid.</li>
 *   <li>The cap limits all late fees of a bill, waived ones included.</li>
 * </ul>
 */
public final class LateFeeSchedule {

    /** A monthly policy charges a bill at most this many times (10 years). */
    public static final int MAX_CHARGES = 120;
    /** How late the job may still make a charge (e.g. after downtime). */
    public static final int CATCH_UP_DAYS = 7;
    /** "Do not look at this bill again" (one-time fee charged, cap reached, charges paid...). */
    public static final LocalDate NEVER = LocalDate.of(9999, 12, 31);

    private LateFeeSchedule() {
    }

    /** A charge to make: its number, its day, the amount and, for a percentage, the rate and the base. */
    public record Charge(int chargeNo, LocalDate chargeOn, BigDecimal amount, BigDecimal percent, BigDecimal base) {
    }

    public static boolean applies(BillingSettings policy, MaintenanceBill bill) {
        return policy.chargesLateFees() && !bill.getStatus().settled()
                && !bill.getDueDate().isBefore(policy.getLateFeeEffectiveFrom());
    }

    public static LocalDate firstChargeOn(BillingSettings policy, LocalDate dueDate, LocalDate issuedOn) {
        LocalDate start = issuedOn.isAfter(dueDate) ? issuedOn : dueDate;
        return start.plusDays(policy.getLateFeeGraceDays() + 1L);
    }

    public static LocalDate chargeOn(LocalDate first, int chargeNo) {
        return first.plusMonths(chargeNo - 1L);
    }

    private static int lastChargeNo(BillingSettings policy) {
        return policy.getLateFeeRepeat() == BillingSettings.Repeat.MONTHLY ? MAX_CHARGES : 1;
    }

    /** Charge numbers due by {@code today} that were not made, oldest first (the catch-up window applied). */
    public static List<Integer> dueChargeNos(BillingSettings policy, MaintenanceBill bill, LocalDate issuedOn,
                                            LocalDate today) {
        List<Integer> due = new ArrayList<>();
        if (!applies(policy, bill)) {
            return due;
        }
        LocalDate first = firstChargeOn(policy, bill.getDueDate(), issuedOn);
        LocalDate oldest = today.minusDays(CATCH_UP_DAYS);
        for (int n = 1; n <= lastChargeNo(policy); n++) {
            LocalDate on = chargeOn(first, n);
            if (on.isAfter(today)) {
                break;
            }
            if (!on.isBefore(oldest) && !charged(bill, n)) {
                due.add(n);
            }
        }
        return due;
    }

    /**
     * Charge {@code chargeNo} as it would be made now, or null when nothing would be charged (charges paid, cap
     * reached).
     */
    public static Charge charge(BillingSettings policy, MaintenanceBill bill, int chargeNo, LocalDate chargeOn) {
        BigDecimal unpaid = bill.unpaidCharges();
        if (unpaid.signum() <= 0) {
            return null;
        }
        boolean percent = policy.getLateFeeType() == BillingSettings.LateFeeType.PERCENT;
        BigDecimal amount = percent
                ? unpaid.multiply(policy.getLateFeeValue()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                : Money.scale(policy.getLateFeeValue());
        if (policy.getLateFeeCap() != null) {
            BigDecimal charged = bill.getLateFees().stream().map(BillLateFee::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            amount = amount.min(policy.getLateFeeCap().subtract(charged));
        }
        if (amount.signum() <= 0) {
            return null;
        }
        return new Charge(chargeNo, chargeOn, Money.scale(amount), percent ? Money.scale(policy.getLateFeeValue()) : null,
                percent ? Money.scale(unpaid) : null);
    }

    /**
     * The next day the job should look at the bill, after it charged what was due {@code today}: the next charge's
     * day, or {@link #NEVER} when no further charge can happen.
     */
    public static LocalDate nextCheck(BillingSettings policy, MaintenanceBill bill, LocalDate issuedOn, LocalDate today) {
        Charge next = upcoming(policy, bill, issuedOn, today);
        return next == null ? NEVER : next.chargeOn().isAfter(today) ? next.chargeOn() : today.plusDays(1);
    }

    /**
     * The next late fee the bill would be charged if it stays unpaid (shown to the resident), or null. A charge due
     * today and not made yet is returned with today's date.
     */
    public static Charge upcoming(BillingSettings policy, MaintenanceBill bill, LocalDate issuedOn, LocalDate today) {
        if (!applies(policy, bill)) {
            return null;
        }
        LocalDate first = firstChargeOn(policy, bill.getDueDate(), issuedOn);
        LocalDate oldest = today.minusDays(CATCH_UP_DAYS);
        for (int n = 1; n <= lastChargeNo(policy); n++) {
            LocalDate on = chargeOn(first, n);
            if (on.isBefore(oldest) || charged(bill, n)) {
                continue;
            }
            return charge(policy, bill, n, on);
        }
        return null;
    }

    private static boolean charged(MaintenanceBill bill, int chargeNo) {
        return bill.getLateFees().stream().anyMatch(f -> f.getChargeNo() == chargeNo);
    }
}
