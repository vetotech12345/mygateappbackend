package com.mygateapp.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.mygateapp.billing.entity.BillLateFee;
import com.mygateapp.billing.entity.BillingSettings;
import com.mygateapp.billing.entity.MaintenanceBill;
import com.mygateapp.billing.service.LateFeeSchedule;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The late fee rules (V23) without a database: when a bill is charged, how much, and when the job looks again. */
class LateFeeScheduleTest {

    private static final LocalDate POLICY_START = LocalDate.of(2026, 1, 1);
    private static final LocalDate DUE = LocalDate.of(2026, 1, 31);
    private static final LocalDate ISSUED = LocalDate.of(2026, 1, 20);

    private static BillingSettings policy(BillingSettings.LateFeeType type, String value, int graceDays,
                                          BillingSettings.Repeat repeat, String cap) {
        BillingSettings policy = BillingSettings.defaults(UUID.randomUUID());
        policy.setLateFeeType(type);
        policy.setLateFeeValue(new BigDecimal(value));
        policy.setLateFeeGraceDays(graceDays);
        policy.setLateFeeRepeat(repeat);
        policy.setLateFeeCap(cap == null ? null : new BigDecimal(cap));
        policy.setLateFeeEffectiveFrom(POLICY_START);
        return policy;
    }

    private static BillingSettings flat(String amount, int graceDays, BillingSettings.Repeat repeat) {
        return policy(BillingSettings.LateFeeType.FLAT, amount, graceDays, repeat, null);
    }

    private static MaintenanceBill bill(String charges, String paid, LocalDate due) {
        MaintenanceBill bill = new MaintenanceBill();
        bill.setDueDate(due);
        bill.getLines().add(new MaintenanceBill.Line("Maintenance", new BigDecimal(charges)));
        bill.setTotal(new BigDecimal(charges));
        bill.setPaid(new BigDecimal(paid));
        bill.setStatus(new BigDecimal(paid).signum() == 0 ? MaintenanceBill.Status.UNPAID
                : MaintenanceBill.Status.PARTIALLY_PAID);
        return bill;
    }

    private static BillLateFee charged(MaintenanceBill bill, int chargeNo, String amount, BillLateFee.Status status) {
        BillLateFee fee = new BillLateFee();
        fee.setChargeNo(chargeNo);
        fee.setAmount(new BigDecimal(amount));
        fee.setStatus(status);
        if (status == BillLateFee.Status.ACTIVE) {
            bill.addLateFee(fee, "Late fee");
        } else {
            bill.getLateFees().add(fee);
        }
        return fee;
    }

    @Test
    void theFirstChargeComesTheDayAfterTheGracePeriod() {
        BillingSettings policy = flat("100", 5, BillingSettings.Repeat.ONCE);
        MaintenanceBill bill = bill("4500", "0", DUE);
        assertThat(LateFeeSchedule.firstChargeOn(policy, DUE, ISSUED)).isEqualTo(LocalDate.of(2026, 2, 6));
        assertThat(LateFeeSchedule.dueChargeNos(policy, bill, ISSUED, LocalDate.of(2026, 2, 5))).isEmpty();
        assertThat(LateFeeSchedule.dueChargeNos(policy, bill, ISSUED, LocalDate.of(2026, 2, 6))).containsExactly(1);
        LateFeeSchedule.Charge charge = LateFeeSchedule.charge(policy, bill, 1, LocalDate.of(2026, 2, 6));
        assertThat(charge.amount()).isEqualByComparingTo("100.00");
        assertThat(charge.percent()).isNull();
        assertThat(charge.base()).isNull();
    }

    @Test
    void aBillIssuedAfterItsDueDateGetsItsGracePeriodFromTheIssueDay() {
        BillingSettings policy = flat("100", 0, BillingSettings.Repeat.ONCE);
        assertThat(LateFeeSchedule.firstChargeOn(policy, LocalDate.of(2026, 1, 10), LocalDate.of(2026, 1, 20)))
                .isEqualTo(LocalDate.of(2026, 1, 21));
    }

    @Test
    void monthlyChargesFallOnTheSameDayOfLaterMonthsClampedToTheMonthEnd() {
        LocalDate first = LocalDate.of(2026, 1, 31);
        assertThat(LateFeeSchedule.chargeOn(first, 1)).isEqualTo(first);
        assertThat(LateFeeSchedule.chargeOn(first, 2)).isEqualTo(LocalDate.of(2026, 2, 28));
        assertThat(LateFeeSchedule.chargeOn(first, 3)).isEqualTo(LocalDate.of(2026, 3, 31));

        BillingSettings policy = flat("100", 0, BillingSettings.Repeat.MONTHLY);
        MaintenanceBill bill = bill("4500", "0", LocalDate.of(2026, 1, 30));
        charged(bill, 1, "100", BillLateFee.Status.ACTIVE);
        assertThat(LateFeeSchedule.nextCheck(policy, bill, ISSUED, LocalDate.of(2026, 1, 31)))
                .isEqualTo(LocalDate.of(2026, 2, 28));
        assertThat(LateFeeSchedule.dueChargeNos(policy, bill, ISSUED, LocalDate.of(2026, 2, 28))).containsExactly(2);
    }

    @Test
    void aChargeMissedForMoreThanAWeekIsSkippedNotChargedLate() {
        BillingSettings once = flat("100", 5, BillingSettings.Repeat.ONCE);
        MaintenanceBill bill = bill("4500", "0", DUE);
        // Charge 1 falls on 6 Feb: still made a week later, not after that.
        assertThat(LateFeeSchedule.dueChargeNos(once, bill, ISSUED, LocalDate.of(2026, 2, 13))).containsExactly(1);
        assertThat(LateFeeSchedule.dueChargeNos(once, bill, ISSUED, LocalDate.of(2026, 2, 14))).isEmpty();
        assertThat(LateFeeSchedule.upcoming(once, bill, ISSUED, LocalDate.of(2026, 2, 14))).isNull();
        assertThat(LateFeeSchedule.nextCheck(once, bill, ISSUED, LocalDate.of(2026, 2, 14))).isEqualTo(LateFeeSchedule.NEVER);

        // Monthly: after downtime only the recent charge is made, never a burst.
        BillingSettings monthly = flat("100", 5, BillingSettings.Repeat.MONTHLY);
        assertThat(LateFeeSchedule.dueChargeNos(monthly, bill, ISSUED, LocalDate.of(2026, 4, 8))).containsExactly(3);
    }

    @Test
    void aPercentageIsOfTheUnpaidChargesNeverOfLateFees() {
        BillingSettings policy = policy(BillingSettings.LateFeeType.PERCENT, "2", 0, BillingSettings.Repeat.MONTHLY, null);
        MaintenanceBill bill = bill("4500", "1000", DUE);
        charged(bill, 1, "70", BillLateFee.Status.ACTIVE);
        assertThat(bill.getTotal()).isEqualByComparingTo("4570");
        LateFeeSchedule.Charge second = LateFeeSchedule.charge(policy, bill, 2, LocalDate.of(2026, 3, 1));
        assertThat(second.amount()).isEqualByComparingTo("70.00");
        assertThat(second.percent()).isEqualByComparingTo("2.00");
        assertThat(second.base()).isEqualByComparingTo("3500.00");
        // 2% of 1,234.56 = 24.6912: rounded to the paisa.
        assertThat(LateFeeSchedule.charge(policy, bill("1234.56", "0", DUE), 1, DUE).amount()).isEqualByComparingTo("24.69");
    }

    @Test
    void nothingMoreIsChargedOnceTheChargesArePaid() {
        BillingSettings policy = flat("100", 0, BillingSettings.Repeat.MONTHLY);
        MaintenanceBill bill = bill("4500", "0", DUE);
        charged(bill, 1, "100", BillLateFee.Status.ACTIVE);
        bill.setPaid(new BigDecimal("4500"));
        bill.setStatus(MaintenanceBill.Status.PARTIALLY_PAID);
        assertThat(bill.unpaidCharges()).isEqualByComparingTo("0");
        assertThat(LateFeeSchedule.charge(policy, bill, 2, LocalDate.of(2026, 3, 1))).isNull();
        assertThat(LateFeeSchedule.nextCheck(policy, bill, ISSUED, LocalDate.of(2026, 2, 2))).isEqualTo(LateFeeSchedule.NEVER);
    }

    @Test
    void theCapLimitsAllLateFeesOfABillWaivedOnesIncluded() {
        BillingSettings policy = policy(BillingSettings.LateFeeType.FLAT, "100", 0, BillingSettings.Repeat.MONTHLY, "250");
        MaintenanceBill bill = bill("4500", "0", DUE);
        charged(bill, 1, "100", BillLateFee.Status.WAIVED);
        charged(bill, 2, "100", BillLateFee.Status.ACTIVE);
        assertThat(LateFeeSchedule.charge(policy, bill, 3, LocalDate.of(2026, 4, 1)).amount()).isEqualByComparingTo("50.00");
        charged(bill, 3, "50", BillLateFee.Status.ACTIVE);
        assertThat(LateFeeSchedule.charge(policy, bill, 4, LocalDate.of(2026, 5, 1))).isNull();
    }

    @Test
    void billsDueBeforeThePolicyStartedAndSettledBillsAreNeverCharged() {
        BillingSettings policy = flat("100", 0, BillingSettings.Repeat.ONCE);
        policy.setLateFeeEffectiveFrom(LocalDate.of(2026, 2, 1));
        MaintenanceBill before = bill("4500", "0", DUE);
        assertThat(LateFeeSchedule.applies(policy, before)).isFalse();
        assertThat(LateFeeSchedule.upcoming(policy, before, ISSUED, LocalDate.of(2026, 2, 5))).isNull();

        MaintenanceBill paid = bill("4500", "4500", LocalDate.of(2026, 2, 10));
        paid.setStatus(MaintenanceBill.Status.PAID);
        assertThat(LateFeeSchedule.dueChargeNos(policy, paid, ISSUED, LocalDate.of(2026, 3, 1))).isEmpty();

        policy.setLateFeeType(BillingSettings.LateFeeType.NONE);
        assertThat(LateFeeSchedule.applies(policy, bill("4500", "0", LocalDate.of(2026, 2, 10)))).isFalse();
    }

    @Test
    void theResidentSeesTheComingChargeUntilItIsMade() {
        BillingSettings policy = flat("100", 5, BillingSettings.Repeat.ONCE);
        MaintenanceBill bill = bill("4500", "0", DUE);
        LateFeeSchedule.Charge coming = LateFeeSchedule.upcoming(policy, bill, ISSUED, LocalDate.of(2026, 1, 25));
        assertThat(coming.chargeOn()).isEqualTo(LocalDate.of(2026, 2, 6));
        assertThat(coming.amount()).isEqualByComparingTo("100.00");
        assertThat(LateFeeSchedule.nextCheck(policy, bill, ISSUED, LocalDate.of(2026, 1, 25))).isEqualTo(LocalDate.of(2026, 2, 6));

        charged(bill, 1, "100", BillLateFee.Status.ACTIVE);
        assertThat(LateFeeSchedule.upcoming(policy, bill, ISSUED, LocalDate.of(2026, 2, 6))).isNull();
        assertThat(LateFeeSchedule.nextCheck(policy, bill, ISSUED, LocalDate.of(2026, 2, 6))).isEqualTo(LateFeeSchedule.NEVER);
    }

    @Test
    void waivingALateFeeShrinksTheBillAndMayLeaveItPaid() {
        MaintenanceBill bill = bill("4500", "0", DUE);
        BillLateFee fee = charged(bill, 1, "100", BillLateFee.Status.ACTIVE);
        assertThat(bill.getLines()).hasSize(2);
        bill.setPaid(new BigDecimal("4500"));
        bill.setStatus(MaintenanceBill.Status.PARTIALLY_PAID);
        bill.removeLateFee(fee);
        assertThat(bill.getTotal()).isEqualByComparingTo("4500");
        assertThat(bill.getLines()).hasSize(1);
        assertThat(bill.getStatus()).isEqualTo(MaintenanceBill.Status.PAID);
    }
}
