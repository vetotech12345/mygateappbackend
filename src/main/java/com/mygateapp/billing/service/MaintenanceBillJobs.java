package com.mygateapp.billing.service;

import com.mygateapp.billing.entity.BillingSettings;
import com.mygateapp.billing.repository.BillingSettingsRepository;
import com.mygateapp.society.entity.Society;
import com.mygateapp.society.repository.SocietyRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Maintenance billing background work (V23): late fees and bill reminders, society by society in the society's time
 * zone. Each bill is handled in its own transaction and every step is idempotent. Switched off with the other jobs
 * ({@code app.jobs.enabled=false}, as in tests, which call {@link #run()} directly).
 */
@Component
public class MaintenanceBillJobs {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceBillJobs.class);
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");
    /** Reminders go out in the society's daytime only. */
    static final int REMINDER_FROM_HOUR = 9;
    static final int REMINDER_UNTIL_HOUR = 21;
    /** Bills handled per society and step in one run; the rest wait for the next run. */
    static final int BATCH = 500;

    private final BillingAutomationService automation;
    private final BillingSettingsRepository settings;
    private final SocietyRepository societies;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public MaintenanceBillJobs(BillingAutomationService automation, BillingSettingsRepository settings,
                               SocietyRepository societies, JdbcTemplate jdbc, Clock clock) {
        this.automation = automation;
        this.settings = settings;
        this.societies = societies;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Returns the number of late fees charged plus reminders sent (used by tests). */
    @Scheduled(fixedDelayString = "${app.jobs.billing-delay:PT15M}", initialDelayString = "PT2M")
    public int run() {
        Instant now = clock.instant();
        int changed = chargeLateFees(now) + sendReminders(now);
        if (changed > 0) {
            log.info("Maintenance billing: {} late fees charged or reminders sent", changed);
        }
        return changed;
    }

    int chargeLateFees(Instant now) {
        int changed = 0;
        for (BillingSettings policy : settings.findChargingLateFees()) {
            UUID societyId = policy.getSocietyId();
            LocalDate today = now.atZone(zone(societyId)).toLocalDate();
            // Bills that can be late by now (due + grace days before today) and that the job has not settled yet.
            List<UUID> ids = jdbc.queryForList("""
                    SELECT id FROM maintenance_bills
                    WHERE society_id = ? AND status IN ('UNPAID', 'PARTIALLY_PAID')
                      AND due_date >= ? AND due_date <= ?
                      AND (late_fee_next_on IS NULL OR late_fee_next_on <= ?)
                    ORDER BY due_date, id
                    LIMIT ?
                    """, UUID.class, societyId, policy.getLateFeeEffectiveFrom(),
                    today.minusDays(policy.getLateFeeGraceDays() + 1L), today, BATCH);
            for (UUID id : ids) {
                changed += safely("late fee", id, () -> automation.chargeLateFees(id, now));
            }
        }
        return changed;
    }

    int sendReminders(Instant now) {
        List<UUID> societyIds = jdbc.queryForList("""
                SELECT DISTINCT society_id FROM maintenance_bills WHERE status IN ('UNPAID', 'PARTIALLY_PAID')
                """, UUID.class);
        if (societyIds.isEmpty()) {
            return 0;
        }
        Map<UUID, BillingSettings> saved = settings.findAllById(societyIds).stream()
                .collect(Collectors.toMap(BillingSettings::getSocietyId, Function.identity()));
        int changed = 0;
        for (UUID societyId : societyIds) {
            BillingSettings policy = saved.getOrDefault(societyId, BillingSettings.defaults(societyId));
            if (!policy.isRemindersEnabled()) {
                continue;
            }
            ZoneId zone = zone(societyId);
            ZonedDateTime local = now.atZone(zone);
            if (local.getHour() < REMINDER_FROM_HOUR || local.getHour() >= REMINDER_UNTIL_HOUR) {
                continue;
            }
            LocalDate today = local.toLocalDate();
            Instant startOfToday = today.atStartOfDay(zone).toInstant();
            for (int offset : BillingSettingsService.offsets(policy.getReminderOffsets())) {
                // Today is the reminder day of bills due on today - offset. A bill issued today already said so.
                List<UUID> ids = jdbc.queryForList("""
                        SELECT b.id FROM maintenance_bills b
                        WHERE b.society_id = ? AND b.status IN ('UNPAID', 'PARTIALLY_PAID') AND b.due_date = ?
                          AND b.issued_at < ?
                          AND NOT EXISTS (SELECT 1 FROM maintenance_bill_reminders r
                                          WHERE r.bill_id = b.id AND r.offset_days = ?)
                        ORDER BY b.id
                        LIMIT ?
                        """, UUID.class, societyId, today.minusDays(offset), startOfToday.atOffset(java.time.ZoneOffset.UTC),
                        offset, BATCH);
                for (UUID id : ids) {
                    changed += safely("reminder", id, () -> automation.remind(id, offset, now) ? 1 : 0);
                }
            }
        }
        return changed;
    }

    private int safely(String what, UUID billId, IntSupplier step) {
        try {
            return step.getAsInt();
        } catch (RuntimeException ex) {
            log.warn("Maintenance billing {} for bill {} failed: {}", what, billId, ex.toString());
            return 0;
        }
    }

    private ZoneId zone(UUID societyId) {
        return societies.findById(societyId).map(Society::zoneId).orElse(DEFAULT_ZONE);
    }
}
