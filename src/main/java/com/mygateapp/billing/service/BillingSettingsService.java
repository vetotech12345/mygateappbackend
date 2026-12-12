package com.mygateapp.billing.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.billing.dto.BillingDtos;
import com.mygateapp.billing.entity.BillingSettings;
import com.mygateapp.billing.repository.BillingSettingsRepository;
import com.mygateapp.exception.ApiException;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.society.entity.Society;
import com.mygateapp.society.repository.SocietyRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A society's late fee policy and bill reminder schedule (V23). The office reads them with BILL_VIEW and changes them
 * with BILL_SETTINGS_MANAGE. A change of the late fee terms applies to bills due on or after its effective date, which
 * cannot be moved into the past, so nobody is charged retroactively.
 */
@Service
public class BillingSettingsService {

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");

    private final BillingSettingsRepository repository;
    private final SocietyRepository societies;
    private final AccessService access;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public BillingSettingsService(BillingSettingsRepository repository, SocietyRepository societies, AccessService access,
                                  AuditService audit, JdbcTemplate jdbc, Clock clock) {
        this.repository = repository;
        this.societies = societies;
        this.access = access;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The society's settings, or the defaults when it never saved any. Never writes. */
    @Transactional(readOnly = true)
    public BillingSettings settingsFor(UUID societyId) {
        return repository.findById(societyId).orElseGet(() -> BillingSettings.defaults(societyId));
    }

    @Transactional(readOnly = true)
    public BillingDtos.SettingsResponse get() {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.BILL_VIEW);
        return toResponse(settingsFor(societyId));
    }

    @Transactional
    public BillingDtos.SettingsResponse update(BillingDtos.UpdateSettingsRequest request) {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.BILL_SETTINGS_MANAGE);
        LocalDate today = clock.instant().atZone(zone(societyId)).toLocalDate();

        BillingSettings settings = repository.findById(societyId)
                .orElseGet(() -> repository.saveAndFlush(BillingSettings.defaults(societyId)));
        Map<String, Object> before = describe(settings);

        BillingSettings.LateFeeType type = request.lateFeeType();
        BigDecimal value = switch (type) {
            case NONE -> BigDecimal.ZERO;
            case FLAT -> required(request.lateFeeAmount(), "lateFeeAmount", "Enter the late fee amount");
            case PERCENT -> required(request.lateFeePercent(), "lateFeePercent", "Enter the late fee percentage");
        };
        int graceDays = request.lateFeeGraceDays() == null ? 0 : request.lateFeeGraceDays();
        BillingSettings.Repeat repeat = request.lateFeeRepeat() == null ? BillingSettings.Repeat.ONCE : request.lateFeeRepeat();
        BigDecimal cap = type == BillingSettings.LateFeeType.NONE || request.lateFeeCap() == null
                ? null : Money.scale(request.lateFeeCap());
        if (type == BillingSettings.LateFeeType.FLAT && cap != null && cap.compareTo(Money.scale(value)) < 0) {
            throw ApiException.field("lateFeeCap", "The cap cannot be less than the late fee itself");
        }

        boolean termsChanged = settings.getLateFeeType() != type
                || settings.getLateFeeValue().compareTo(Money.scale(value)) != 0
                || settings.getLateFeeGraceDays() != graceDays
                || settings.getLateFeeRepeat() != repeat
                || !sameAmount(settings.getLateFeeCap(), cap);
        LocalDate effectiveFrom = null;
        if (type != BillingSettings.LateFeeType.NONE) {
            LocalDate requested = request.lateFeeEffectiveFrom();
            LocalDate stored = settings.getLateFeeEffectiveFrom();
            if (requested == null) {
                // Unchanged terms keep their date; new or changed terms start today.
                effectiveFrom = !termsChanged && stored != null ? stored : today;
            } else if (requested.isBefore(today) && !(requested.equals(stored) && !termsChanged)) {
                throw ApiException.field("lateFeeEffectiveFrom",
                        "Late fees cannot start in the past: choose today or a later day");
            } else {
                effectiveFrom = requested;
            }
        }

        List<Integer> days = request.reminderDays() == null
                ? offsets(settings.getReminderOffsets())
                : request.reminderDays().stream().distinct().sorted().toList();
        if (days.isEmpty() && request.remindersEnabled()) {
            throw ApiException.field("reminderDays", "Choose at least one reminder day, or turn reminders off");
        }

        settings.setLateFeeType(type);
        settings.setLateFeeValue(Money.scale(value));
        settings.setLateFeeGraceDays(graceDays);
        settings.setLateFeeRepeat(repeat);
        settings.setLateFeeCap(cap);
        settings.setLateFeeEffectiveFrom(effectiveFrom);
        settings.setRemindersEnabled(request.remindersEnabled());
        if (!days.isEmpty()) {
            settings.setReminderOffsets(days.stream().map(String::valueOf).collect(Collectors.joining(",")));
        }
        settings.setUpdatedBy(access.currentUserId());
        repository.saveAndFlush(settings);

        if (termsChanged || !Objects.equals(before.get("lateFeeEffectiveFrom"), String.valueOf(effectiveFrom))) {
            // The late fee job looks at every unsettled bill again under the new terms.
            jdbc.update("""
                    UPDATE maintenance_bills SET late_fee_next_on = NULL
                    WHERE society_id = ? AND status IN ('UNPAID', 'PARTIALLY_PAID') AND late_fee_next_on IS NOT NULL
                    """, societyId);
        }
        Map<String, Object> after = describe(settings);
        if (!after.equals(before)) {
            audit.record(societyId, "BILLING_SETTINGS_UPDATED", "SOCIETY", societyId,
                    "Changed the late fee policy or the bill reminders", Map.of("before", before, "after", after));
        }
        return toResponse(settings);
    }

    // ------------------------------------------------------------------ helpers

    /** Reminder days of a settings row, e.g. "-3,0,7" -> [-3, 0, 7]. */
    public static List<Integer> offsets(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        return Arrays.stream(stored.split(",")).map(String::trim).map(Integer::valueOf).distinct().sorted().toList();
    }

    static BillingDtos.SettingsResponse toResponse(BillingSettings s) {
        boolean flat = s.getLateFeeType() == BillingSettings.LateFeeType.FLAT;
        boolean percent = s.getLateFeeType() == BillingSettings.LateFeeType.PERCENT;
        return new BillingDtos.SettingsResponse(s.getLateFeeType(),
                flat ? Money.of(s.getLateFeeValue(), "INR") : null,
                percent ? Money.scale(s.getLateFeeValue()).toPlainString() : null,
                s.getLateFeeGraceDays(), s.getLateFeeRepeat(), Money.of(s.getLateFeeCap(), "INR"),
                s.getLateFeeEffectiveFrom(), s.isRemindersEnabled(), offsets(s.getReminderOffsets()), s.getUpdatedAt());
    }

    private static Map<String, Object> describe(BillingSettings s) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("lateFeeType", s.getLateFeeType().name());
        d.put("lateFeeValue", Money.scale(s.getLateFeeValue()).toPlainString());
        d.put("lateFeeGraceDays", s.getLateFeeGraceDays());
        d.put("lateFeeRepeat", s.getLateFeeRepeat().name());
        d.put("lateFeeCap", s.getLateFeeCap() == null ? "none" : Money.scale(s.getLateFeeCap()).toPlainString());
        d.put("lateFeeEffectiveFrom", String.valueOf(s.getLateFeeEffectiveFrom()));
        d.put("remindersEnabled", s.isRemindersEnabled());
        d.put("reminderDays", s.getReminderOffsets());
        return d;
    }

    private static BigDecimal required(BigDecimal value, String field, String message) {
        if (value == null) {
            throw ApiException.field(field, message);
        }
        return value;
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private ZoneId zone(UUID societyId) {
        return societies.findById(societyId).map(Society::zoneId).orElse(DEFAULT_ZONE);
    }
}
