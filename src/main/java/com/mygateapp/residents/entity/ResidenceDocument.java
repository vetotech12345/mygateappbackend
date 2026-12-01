package com.mygateapp.residents.entity;

import com.mygateapp.common.IdentifiedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** Proof attached to an "Add Home" request: a sale deed (owners) or a rental agreement (tenants). */
@Entity
@Table(name = "flat_membership_documents")
@Getter
@Setter
public class ResidenceDocument extends IdentifiedEntity {

    public enum Kind {
        SALE_DEED("Sale deed"),
        RENTAL_AGREEMENT("Rental agreement");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public static Kind forRelation(FlatMembership.Relation relation) {
            return relation.isTenant() ? RENTAL_AGREEMENT : SALE_DEED;
        }
    }

    @Column(name = "membership_id", nullable = false, updatable = false)
    private UUID membershipId;

    @Column(name = "file_id", nullable = false, updatable = false)
    private UUID fileId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 20, updatable = false)
    private Kind kind;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
