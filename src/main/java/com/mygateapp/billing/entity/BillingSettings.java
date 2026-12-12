package com.mygateapp.billing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * A society's late fee policy and bill reminder schedule (V23). A society without a row uses {@link #defaults}: no
 * late fee, reminders 3 days before, on and 7 days after the due date.
 */
@Entity
@Table(name = "society_billing_settings")
@Getter
@Setter
public class BillingSettings {

    public enum LateFeeType { NONE, FLAT, PERCENT }

    public enum Repeat { ONCE, MONTHLY }

    public static final String DEFAULT_REMINDER_OFFSETS = "-3,0,7";

    @Id
    @Column(name = "society_id", nullable = false, updatable = false)
    private UUID societyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "late_fee_type", nullable = false, length = 10)
    private LateFeeType lateFeeType = LateFeeType.NONE;

    /** FLAT: rupees per charge. PERCENT: percent of the unpaid charges per charge. 0 for NONE. */
    @Column(name = "late_fee_value", nullable = false, precision = 12, scale = 2)
    private BigDecimal lateFeeValue = BigDecimal.ZERO;

    @Column(name = "late_fee_grace_days", nullable = false)
    private int lateFeeGraceDays;

    @Enumerated(EnumType.STRING)
    @Column(name = "late_fee_repeat", nullable = false, length = 10)
    private Repeat lateFeeRepeat = Repeat.ONCE;

    @Column(name = "late_fee_cap", precision = 12, scale = 2)
    private BigDecimal lateFeeCap;

    /** Bills due before this day are never charged a late fee. */
    @Column(name = "late_fee_effective_from")
    private LocalDate lateFeeEffectiveFrom;

    @Column(name = "reminders_enabled", nullable = false)
    private boolean remindersEnabled = true;

    /** Days relative to the due date, ascending, comma separated (e.g. "-3,0,7"). */
    @Column(name = "reminder_offsets", nullable = false, length = 40)
    private String reminderOffsets = DEFAULT_REMINDER_OFFSETS;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    /** What a society that never saved its settings works with (not saved). */
    public static BillingSettings defaults(UUID societyId) {
        BillingSettings settings = new BillingSettings();
        settings.setSocietyId(societyId);
        return settings;
    }

    public boolean chargesLateFees() {
        return lateFeeType != LateFeeType.NONE && lateFeeEffectiveFrom != null && lateFeeValue.signum() > 0;
    }
}
