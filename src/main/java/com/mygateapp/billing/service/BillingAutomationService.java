package com.mygateapp.billing.service;

import com.mygateapp.billing.entity.BillLateFee;
import com.mygateapp.billing.entity.BillingSettings;
import com.mygateapp.billing.entity.MaintenanceBill;
import com.mygateapp.billing.repository.BillLateFeeRepository;
import com.mygateapp.billing.repository.BillingSettingsRepository;
import com.mygateapp.billing.repository.MaintenanceBillRepository;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.society.entity.Society;
import com.mygateapp.society.repository.SocietyRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The billing job's work on one bill, each call in its own transaction (V23): charging the late fees that are due and
 * sending a scheduled reminder. Both are idempotent (a charge number and a reminder day are used once per bill), so
 * several instances may run the job at the same time.
 */
@Service
public class BillingAutomationService {

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final MaintenanceBillRepository bills;
    private final BillLateFeeRepository lateFees;
    private final BillingSettingsRepository settings;
    private final SocietyRepository societies;
    private final FlatMembershipRepository flatMemberships;
    private final NotificationService notifications;
    private final JdbcTemplate jdbc;

    public BillingAutomationService(MaintenanceBillRepository bills, BillLateFeeRepository lateFees,
                                    BillingSettingsRepository settings, SocietyRepository societies,
                                    FlatMembershipRepository flatMemberships, NotificationService notifications,
                                    JdbcTemplate jdbc) {
        this.bills = bills;
        this.lateFees = lateFees;
        this.settings = settings;
        this.societies = societies;
        this.flatMemberships = flatMemberships;
        this.notifications = notifications;
        this.jdbc = jdbc;
    }

    /**
     * Charges the late fees due on the bill by {@code now} and records when to look at it again. Returns the number of
     * charges made. The bill is locked first and the policy read after, so a policy change cannot be overtaken.
     */
    @Transactional
    public int chargeLateFees(UUID billId, Instant now) {
        MaintenanceBill bill = bills.findByIdForUpdate(billId).orElse(null);
        if (bill == null) {
            return 0;
        }
        ZoneId zone = zone(bill.getSocietyId());
        LocalDate today = now.atZone(zone).toLocalDate();
        LocalDate issuedOn = bill.getIssuedAt().atZone(zone).toLocalDate();
        BillingSettings policy = settings.findById(bill.getSocietyId())
                .orElseGet(() -> BillingSettings.defaults(bill.getSocietyId()));

        int charged = 0;
        List<Integer> due = LateFeeSchedule.dueChargeNos(policy, bill, issuedOn, today);
        if (!due.isEmpty()) {
            LocalDate first = LateFeeSchedule.firstChargeOn(policy, bill.getDueDate(), issuedOn);
            for (int chargeNo : due) {
                LateFeeSchedule.Charge charge = LateFeeSchedule.charge(policy, bill, chargeNo,
                        LateFeeSchedule.chargeOn(first, chargeNo));
                if (charge == null) {
                    break;
                }
                BillLateFee fee = new BillLateFee();
                fee.setSocietyId(bill.getSocietyId());
                fee.setBill(bill);
                fee.setChargeNo(charge.chargeNo());
                fee.setChargedOn(charge.chargeOn());
                fee.setAmount(charge.amount());
                fee.setPercent(charge.percent());
                fee.setBaseAmount(charge.base());
                lateFees.save(fee);
                bill.addLateFee(fee, label(policy, charge));
                charged++;
            }
            bills.flush();
        }
        jdbc.update("UPDATE maintenance_bills SET late_fee_next_on = ? WHERE id = ?",
                LateFeeSchedule.nextCheck(policy, bill, issuedOn, today), billId);
        if (charged > 0) {
            BillLateFee last = bill.getLateFees().getLast();
            String what = charged == 1 ? MaintenanceBillService.rupees(last.getAmount()) + " late fee"
                    : charged + " late fees";
            notifications.notifyUsers(flatMemberships.findActiveResidentUserIds(List.of(bill.getFlat().getId())),
                    bill.getSocietyId(), NotificationType.MAINTENANCE_BILL, "Late fee added",
                    what + " added to your bill for " + MONTH.format(bill.getPeriod()) + ". "
                            + MaintenanceBillService.rupees(bill.balance()) + " is now due.",
                    Notification.ReferenceType.MAINTENANCE_BILL, bill.getId());
        }
        return charged;
    }

    /**
     * Sends the reminder of schedule day {@code offsetDays} for the bill, unless it was sent already or the bill was
     * settled meanwhile. Returns whether a reminder went out.
     */
    @Transactional
    public boolean remind(UUID billId, int offsetDays, Instant now) {
        int inserted = jdbc.update("""
                INSERT INTO maintenance_bill_reminders (bill_id, offset_days, sent_at) VALUES (?, ?, ?)
                ON CONFLICT (bill_id, offset_days) DO NOTHING
                """, billId, offsetDays, now.atOffset(ZoneOffset.UTC));
        if (inserted == 0) {
            return false;
        }
        MaintenanceBill bill = bills.findById(billId).orElse(null);
        if (bill == null || bill.getStatus().settled()) {
            return false;
        }
        ZoneId zone = zone(bill.getSocietyId());
        LocalDate today = now.atZone(zone).toLocalDate();
        long days = ChronoUnit.DAYS.between(today, bill.getDueDate());
        String month = MONTH.format(bill.getPeriod());
        String amount = MaintenanceBillService.rupees(bill.balance());
        String title;
        String body;
        if (days > 1) {
            title = "Maintenance bill due in " + days + " days";
            body = amount + " for " + month + " is due on " + DAY.format(bill.getDueDate()) + ".";
        } else if (days == 1) {
            title = "Maintenance bill due tomorrow";
            body = amount + " for " + month + " is due tomorrow.";
        } else if (days == 0) {
            title = "Maintenance bill due today";
            body = amount + " for " + month + " is due today.";
        } else {
            title = "Maintenance bill overdue";
            body = amount + " for " + month + " was due on " + DAY.format(bill.getDueDate()) + ".";
        }
        BillingSettings policy = settings.findById(bill.getSocietyId())
                .orElseGet(() -> BillingSettings.defaults(bill.getSocietyId()));
        LateFeeSchedule.Charge next = LateFeeSchedule.upcoming(policy, bill,
                bill.getIssuedAt().atZone(zone).toLocalDate(), today);
        if (next != null && next.chargeOn().isAfter(today)) {
            body += " Pay before " + DAY.format(next.chargeOn()) + " to avoid a late fee of "
                    + MaintenanceBillService.rupees(next.amount()) + ".";
        }
        notifications.notifyUsers(flatMemberships.findActiveResidentUserIds(List.of(bill.getFlat().getId())),
                bill.getSocietyId(), NotificationType.MAINTENANCE_BILL, title, body,
                Notification.ReferenceType.MAINTENANCE_BILL, bill.getId());
        return true;
    }

    /** "Late fee" for a one-time policy, "Late fee (Dec 2026)" for monthly charges. */
    static String label(BillingSettings policy, LateFeeSchedule.Charge charge) {
        return policy.getLateFeeRepeat() == BillingSettings.Repeat.MONTHLY
                ? "Late fee (" + SHORT_MONTH.format(charge.chargeOn()) + ")" : "Late fee";
    }

    private ZoneId zone(UUID societyId) {
        return societies.findById(societyId).map(Society::zoneId).orElse(DEFAULT_ZONE);
    }
}
