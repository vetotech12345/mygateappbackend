package com.mygateapp.visitors.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.common.gate.GateMovement;
import com.mygateapp.common.gate.MovementStatus;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.guards.entity.SocietyGate;
import com.mygateapp.users.entity.User;
import com.mygateapp.visitors.enums.VisitorEnums.ApprovalStatus;
import com.mygateapp.visitors.enums.VisitorEnums.DisplayStatus;
import com.mygateapp.visitors.enums.VisitorEnums.EntryMode;
import com.mygateapp.visitors.enums.VisitorEnums.Source;
import com.mygateapp.visitors.enums.VisitorEnums.VisitorType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.Setter;

/**
 * One visit: either a walk-in request registered by a guard, or an invitation (pre-approval) created by a resident.
 * A one-time invitation ({@link EntryMode#SINGLE}) uses the same row for entry and exit. A multiple-entry pass
 * ({@link EntryMode#MULTIPLE}) never enters itself: each entry is a new visit row whose {@code passId} is the pass.
 */
@Entity
@Table(name = "visitors")
@Getter
@Setter
public class Visitor extends VersionedEntity {

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "flat_id", nullable = false)
    private Flat flat;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "gate_id")
    private SocietyGate gate;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 20)
    private Source source;

    @Column(name = "name", nullable = false, length = 60)
    private String name;

    @Column(name = "mobile", length = 15)
    private String mobile;

    @Enumerated(EnumType.STRING)
    @Column(name = "visitor_type", nullable = false, length = 20)
    private VisitorType visitorType;

    @Column(name = "purpose", nullable = false, length = 120)
    private String purpose;

    @Column(name = "vehicle_number", length = 13)
    private String vehicleNumber;

    @Column(name = "guest_count", nullable = false)
    private int guestCount = 1;

    @Column(name = "photo_file_id")
    private UUID photoFileId;

    @Column(name = "notes", length = 200)
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(name = "approval_status", nullable = false, length = 20)
    private ApprovalStatus approvalStatus;

    @Embedded
    private GateMovement movement = new GateMovement();

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "decided_by")
    private User decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "rejection_reason", length = 200)
    private String rejectionReason;

    @Column(name = "pass_code", length = 6)
    private String passCode;

    @Column(name = "valid_from")
    private Instant validFrom;

    @Column(name = "valid_until")
    private Instant validUntil;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "anonymized_at")
    private Instant anonymizedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_mode", nullable = false, length = 10)
    private EntryMode entryMode = EntryMode.SINGLE;

    /** Multiple-entry passes: the most entries allowed, or {@code null} for any number inside the window. */
    @Column(name = "max_entries")
    private Integer maxEntries;

    @Column(name = "entries_used", nullable = false)
    private int entriesUsed;

    /** Random per invitation; with the server key it signs the pass's QR code. {@code null}: no QR (pre-V19). */
    @Column(name = "qr_nonce", length = 32)
    private String qrNonce;

    /** A visit made with a multiple-entry pass: that pass. */
    @Column(name = "pass_id")
    private UUID passId;

    /** Recurring invitations: the days ({@code MON,WED,FRI}) and daily window, in the society's time zone. */
    @Column(name = "recurrence_days", length = 27)
    private String recurrenceDays;

    @Column(name = "daily_start")
    private LocalTime dailyStart;

    @Column(name = "daily_end")
    private LocalTime dailyEnd;

    public boolean isInvitation() {
        return source == Source.INVITATION;
    }

    /** A resident's pass (one-time or multiple entries), as opposed to a walk-in or a visit made with a pass. */
    public boolean isPass() {
        return source == Source.INVITATION && passId == null;
    }

    public boolean isMultipleEntryPass() {
        return entryMode == EntryMode.MULTIPLE;
    }

    /** Entries still allowed, or {@code null} when unlimited. */
    public Integer entriesLeft() {
        if (entryMode == EntryMode.SINGLE) {
            return movement.hasEntered() ? 0 : 1;
        }
        return maxEntries == null ? null : Math.max(0, maxEntries - entriesUsed);
    }

    public boolean isRecurring() {
        return recurrenceDays != null;
    }

    public Set<DayOfWeek> recurrenceDaySet() {
        return fromCodes(recurrenceDays);
    }

    public void setRecurrence(Set<DayOfWeek> days, LocalTime start, LocalTime end) {
        this.recurrenceDays = days == null || days.isEmpty() ? null : toCodes(days);
        this.dailyStart = recurrenceDays == null ? null : start;
        this.dailyEnd = recurrenceDays == null ? null : end;
    }

    /** Whether {@code at} falls in one of the scheduled slots (the validity window is checked separately). */
    public boolean isInSchedule(Instant at, ZoneId zone) {
        if (!isRecurring()) {
            return true;
        }
        ZonedDateTime local = at.atZone(zone);
        LocalTime time = local.toLocalTime();
        return recurrenceDaySet().contains(local.getDayOfWeek()) && !time.isBefore(dailyStart) && !time.isAfter(dailyEnd);
    }

    /** {@code MON,WED,FRI} in week order. */
    public static String toCodes(Set<DayOfWeek> days) {
        return days.stream().sorted().map(Visitor::code).collect(Collectors.joining(","));
    }

    public static Set<DayOfWeek> fromCodes(String codes) {
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        if (codes != null) {
            for (String code : codes.split(",")) {
                Arrays.stream(DayOfWeek.values()).filter(d -> code(d).equals(code)).findFirst().ifPresent(days::add);
            }
        }
        return days;
    }

    public static String code(DayOfWeek day) {
        return day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toUpperCase(Locale.ENGLISH);
    }

    public boolean isWithinWindow(Instant at) {
        return validFrom != null && validUntil != null && !at.isBefore(validFrom) && !at.isAfter(validUntil);
    }

    public DisplayStatus displayStatus() {
        MovementStatus movementStatus = movement.getStatus();
        if (movementStatus == MovementStatus.INSIDE) {
            return DisplayStatus.CHECKED_IN;
        }
        if (movementStatus == MovementStatus.EXITED) {
            return DisplayStatus.CHECKED_OUT;
        }
        if (approvalStatus == ApprovalStatus.APPROVED && isInvitation()) {
            return DisplayStatus.PRE_APPROVED;
        }
        return DisplayStatus.valueOf(approvalStatus.name());
    }
}
