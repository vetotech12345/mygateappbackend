package com.mygateapp.safety.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.guards.entity.SocietyGate;
import com.mygateapp.users.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * A parent's permission for a child of the flat (a minor family member) to leave the premises in a time window.
 * ACTIVE -> EXITED -> RETURNED; ACTIVE can become CANCELLED (parent) or EXPIRED (window ended unused, job).
 */
@Entity
@Table(name = "kid_exit_passes")
@Getter
@Setter
public class KidExitPass extends VersionedEntity {

    public enum Status { ACTIVE, EXITED, RETURNED, CANCELLED, EXPIRED }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "flat_id", nullable = false)
    private Flat flat;

    /** {@code family_members.id}; the name is kept so the pass outlives the member record. */
    @Column(name = "child_member_id", nullable = false)
    private UUID childMemberId;

    @Column(name = "child_name", nullable = false, length = 60)
    private String childName;

    @Column(name = "valid_from", nullable = false)
    private Instant validFrom;

    @Column(name = "valid_until", nullable = false)
    private Instant validUntil;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.ACTIVE;

    /** Who goes with the child; null means alone. */
    @Column(name = "companion", length = 80)
    private String companion;

    @Column(name = "note", length = 80)
    private String note;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @Column(name = "exit_at")
    private Instant exitAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "exit_gate_id")
    private SocietyGate exitGate;

    @Column(name = "exit_recorded_by")
    private UUID exitRecordedBy;

    @Column(name = "exit_recorded_by_name", length = 80)
    private String exitRecordedByName;

    @Column(name = "return_at")
    private Instant returnAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "return_gate_id")
    private SocietyGate returnGate;

    @Column(name = "return_recorded_by")
    private UUID returnRecordedBy;

    @Column(name = "return_recorded_by_name", length = 80)
    private String returnRecordedByName;

    /** When the pass was cancelled or expired. */
    @Column(name = "closed_at")
    private Instant closedAt;
}
