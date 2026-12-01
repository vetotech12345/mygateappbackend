package com.mygateapp.residents.entity;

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
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * A resident's link to a flat — the "resident" resource of the API ({@code /residents/{id}} is this id).
 * Ended memberships are kept as occupancy history.
 */
@Entity
@Table(name = "flat_memberships")
@Getter
@Setter
public class FlatMembership extends VersionedEntity {

    /** FAMILY: a household member given app access by the flat's residents (V10); not a registered resident. */
    public enum Occupancy { OWNER, TENANT, FAMILY }

    public enum Status { PENDING, ACTIVE, REJECTED, ENDED }

    /** "You are" in the Add Home flow. Family members of a tenant are added by the tenant from My Family. */
    public enum Relation {
        OWNER(Occupancy.OWNER, "Flat owner"),
        CO_OWNER(Occupancy.OWNER, "Co-owner"),
        OWNER_FAMILY(Occupancy.FAMILY, "Family member of the owner"),
        TENANT(Occupancy.TENANT, "Tenant");

        private final Occupancy occupancy;
        private final String label;

        Relation(Occupancy occupancy, String label) {
            this.occupancy = occupancy;
            this.label = label;
        }

        public Occupancy occupancy() {
            return occupancy;
        }

        public String label() {
            return label;
        }

        public boolean isTenant() {
            return this == TENANT;
        }
    }

    /** Occupancy status in the Add Home flow. Only owners can say the flat is let out or empty. */
    public enum OccupancyStatus {
        RESIDING("Currently residing"),
        MOVING_IN("Moving in"),
        LET_OUT("Flat is let out"),
        VACANT("Flat is empty");

        private final String label;

        OccupancyStatus(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public boolean allowedFor(Relation relation) {
            return this == RESIDING || this == MOVING_IN || relation == Relation.OWNER || relation == Relation.CO_OWNER;
        }
    }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "flat_id", nullable = false)
    private Flat flat;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(name = "occupancy_type", nullable = false, length = 20)
    private Occupancy occupancy;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "is_primary", nullable = false)
    private boolean primary;

    @Column(name = "requested_by")
    private UUID requestedBy;

    @Column(name = "approved_by")
    private UUID approvedBy;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "start_date")
    private LocalDate startDate;

    @Column(name = "end_date")
    private LocalDate endDate;

    @Column(name = "end_reason", length = 200)
    private String endReason;

    /** What the person said they are when asking to join ("Add Home"); null for office-added residents. */
    @Enumerated(EnumType.STRING)
    @Column(name = "relation", length = 20)
    private Relation relation;

    @Enumerated(EnumType.STRING)
    @Column(name = "occupancy_status", length = 20)
    private OccupancyStatus occupancyStatus;

    /** Owner details a tenant gave to help the office verify the request. */
    @Column(name = "owner_name", length = 60)
    private String ownerName;

    @Column(name = "owner_mobile", length = 15)
    private String ownerMobile;

    /** True when the person asked to join from the app ("Add Home") rather than being added by the office or owner. */
    @Column(name = "self_requested", nullable = false)
    private boolean selfRequested;

    public boolean isActive() {
        return status == Status.ACTIVE;
    }
}
