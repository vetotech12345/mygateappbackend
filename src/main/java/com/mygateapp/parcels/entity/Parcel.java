package com.mygateapp.parcels.entity;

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
 * A parcel kept for a flat at the security desk (V26), collected by the flat with its collection code. The code itself
 * is never stored: see {@code ParcelCodes}.
 */
@Entity
@Table(name = "parcels")
@Getter
@Setter
public class Parcel extends VersionedEntity {

    public enum Status { RECEIVED, COLLECTED, RETURNED }

    /** Where the parcel waits: at the security desk, or in a parcel locker (no locker system is connected yet). */
    public enum Storage { DESK, LOCKER }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "flat_id", nullable = false)
    private Flat flat;

    /** The gate whose desk keeps the parcel. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "gate_id", nullable = false)
    private SocietyGate gate;

    /** The delivery the resident asked to leave at the gate, when the parcel came that way. */
    @Column(name = "delivery_id")
    private UUID deliveryId;

    @Column(name = "courier", nullable = false, length = 60)
    private String courier;

    @Column(name = "package_count", nullable = false)
    private int packageCount = 1;

    @Column(name = "description", length = 200)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "storage", nullable = false, length = 10)
    private Storage storage = Storage.DESK;

    @Column(name = "locker_ref", length = 60)
    private String lockerRef;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    /** The guard who took the parcel in (none for a locker). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "received_by")
    private User receivedBy;

    @Column(name = "code_version", nullable = false)
    private int codeVersion = 1;

    @Column(name = "code_failures", nullable = false)
    private int codeFailures;

    @Column(name = "closed_at")
    private Instant closedAt;

    /** The guard who handed the parcel over or returned it (none for a locker pickup). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "closed_by")
    private User closedBy;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "closed_gate_id")
    private SocietyGate closedGate;

    /** Who took the parcel, as the guard noted it (optional; removed after the retention period). */
    @Column(name = "collected_by_name", length = 60)
    private String collectedByName;

    @Column(name = "return_reason", length = 200)
    private String returnReason;

    @Column(name = "anonymized_at")
    private Instant anonymizedAt;
}
