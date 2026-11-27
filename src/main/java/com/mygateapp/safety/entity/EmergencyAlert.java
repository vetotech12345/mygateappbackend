package com.mygateapp.safety.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.users.entity.User;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * An SOS raised by a resident for their flat. RAISED -> ACKNOWLEDGED -> RESPONDING -> RESOLVED, or CANCELLED by the
 * resident while open. A flat has at most one open alert.
 */
@Entity
@Table(name = "emergency_alerts")
@Getter
@Setter
public class EmergencyAlert extends VersionedEntity {

    /** Codes match the Flutter {@code AlertCategory} enum. */
    public enum Category {
        MEDICAL("Medical emergency"), FIRE("Fire"), SECURITY("Security threat"), LIFT_STUCK("Lift stuck"),
        ANIMAL("Animal / pest"), OTHER("Emergency");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum Status { RAISED, ACKNOWLEDGED, RESPONDING, RESOLVED, CANCELLED }

    public static final Set<Status> OPEN = EnumSet.of(Status.RAISED, Status.ACKNOWLEDGED, Status.RESPONDING);
    public static final Set<Status> CLOSED = EnumSet.of(Status.RESOLVED, Status.CANCELLED);

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "flat_id", nullable = false)
    private Flat flat;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 20)
    private Category category;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.RAISED;

    @Column(name = "note", length = 200)
    private String note;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "raised_by", nullable = false)
    private User raisedBy;

    @Column(name = "raised_at", nullable = false)
    private Instant raisedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "acknowledged_by")
    private User acknowledgedBy;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    @Column(name = "responding_at")
    private Instant respondingAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "closed_by")
    private UUID closedBy;

    @Column(name = "closing_note", length = 200)
    private String closingNote;

    /** Household members told about the alert, as names (snapshot taken when it was raised). */
    @ElementCollection
    @CollectionTable(name = "emergency_alert_notified", joinColumns = @JoinColumn(name = "alert_id"))
    @OrderColumn(name = "position")
    @Column(name = "name", nullable = false, length = 60)
    private List<String> notifiedFamily = new ArrayList<>();

    public boolean isOpen() {
        return OPEN.contains(status);
    }
}
