package com.mygateapp.amenities.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.users.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * One slot of an amenity held by a flat. PENDING bookings wait for the society office (amenities that need approval);
 * the others start CONFIRMED. A CONFIRMED booking whose end has passed is reported as COMPLETED (not stored).
 */
@Entity
@Table(name = "amenity_bookings")
@Getter
@Setter
public class AmenityBooking extends VersionedEntity {

    /** Stored statuses. The wire form adds COMPLETED, see {@link #statusAt(Instant)}. */
    public enum Status { PENDING, CONFIRMED, REJECTED, CANCELLED }

    /** Wire statuses, matching the Flutter {@code AmenityBookingStatus} enum. */
    public enum View { PENDING, CONFIRMED, REJECTED, CANCELLED, COMPLETED }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "amenity_id", nullable = false)
    private Amenity amenity;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "flat_id", nullable = false)
    private Flat flat;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "ends_at", nullable = false)
    private Instant endsAt;

    @Column(name = "guests", nullable = false)
    private int guests;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "fee", nullable = false, precision = 12, scale = 2)
    private BigDecimal fee;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "cancel_cutoff_minutes", nullable = false)
    private int cancelCutoffMinutes;

    @Column(name = "note", length = 200)
    private String note;

    @Column(name = "rejection_reason", length = 200)
    private String rejectionReason;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booked_by", nullable = false)
    private User bookedBy;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "cancelled_by")
    private UUID cancelledBy;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    /** PENDING or CONFIRMED: the booking holds its slot. */
    public boolean isActive() {
        return status == Status.PENDING || status == Status.CONFIRMED;
    }

    public View statusAt(Instant now) {
        if (status == Status.CONFIRMED && !endsAt.isAfter(now)) {
            return View.COMPLETED;
        }
        return View.valueOf(status.name());
    }

    /** Last moment the resident may cancel. */
    public Instant cancelDeadline() {
        return startsAt.minusSeconds(cancelCutoffMinutes * 60L);
    }
}
