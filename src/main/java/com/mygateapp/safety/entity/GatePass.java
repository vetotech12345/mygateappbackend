package com.mygateapp.safety.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.guards.entity.SocietyGate;
import com.mygateapp.users.entity.User;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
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
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A resident's permission to take items out of the society. The carrier shows the 6-digit code; security lets the
 * items out once (EXITED) or stops them (REJECTED). Unused passes become CANCELLED (resident) or EXPIRED (job).
 */
@Entity
@Table(name = "gate_passes")
@Getter
@Setter
public class GatePass extends VersionedEntity {

    /** Codes match the Flutter {@code GatePassPurpose} enum. */
    public enum Purpose { SHIFTING, REPAIR, SALE, DONATION, OTHER }

    public enum Status { ACTIVE, EXITED, REJECTED, CANCELLED, EXPIRED }

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    public static class Item {

        @Column(name = "name", nullable = false, length = 60)
        private String name;

        @Column(name = "quantity", nullable = false)
        private int quantity;

        public Item(String name, int quantity) {
            this.name = name;
            this.quantity = quantity;
        }
    }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "flat_id", nullable = false)
    private Flat flat;

    @Column(name = "code", nullable = false, length = 6)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, length = 20)
    private Purpose purpose;

    @ElementCollection
    @CollectionTable(name = "gate_pass_items", joinColumns = @JoinColumn(name = "gate_pass_id"))
    @OrderColumn(name = "position")
    private List<Item> items = new ArrayList<>();

    @Column(name = "carrier_name", nullable = false, length = 60)
    private String carrierName;

    @Column(name = "carrier_mobile", length = 15)
    private String carrierMobile;

    @Column(name = "vehicle_number", length = 20)
    private String vehicleNumber;

    @Column(name = "valid_from", nullable = false)
    private Instant validFrom;

    @Column(name = "valid_until", nullable = false)
    private Instant validUntil;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.ACTIVE;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @Column(name = "checked_at")
    private Instant checkedAt;

    @Column(name = "checked_by")
    private UUID checkedBy;

    @Column(name = "checked_by_name", length = 80)
    private String checkedByName;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "gate_id")
    private SocietyGate gate;

    @Column(name = "rejection_reason", length = 200)
    private String rejectionReason;

    /** When the pass was cancelled or expired. */
    @Column(name = "closed_at")
    private Instant closedAt;
}
