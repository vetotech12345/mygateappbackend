package com.mygateapp.residents.entity;

import com.mygateapp.common.AuditedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * A household member of a flat. Every resident of the flat sees and manages the same list; the member stays listed
 * while the membership it was added under ({@code flatMembershipId}) is active. With app access the member has a
 * FAMILY flat membership ({@code accessMembershipId}) and signs in as a resident of the flat.
 */
@Entity
@Table(name = "family_members")
@Getter
@Setter
public class FamilyMember extends AuditedEntity {

    @Column(name = "flat_membership_id", nullable = false)
    private UUID flatMembershipId;

    @Column(name = "flat_id", nullable = false)
    private UUID flatId;

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @Column(name = "name", nullable = false, length = 60)
    private String name;

    /** A {@link FamilyRelation} code. */
    @Column(name = "relation", nullable = false, length = 30)
    private String relation;

    @Column(name = "mobile", length = 15)
    private String mobile;

    /** Under 18. Children cannot get app access; kid exit passes are for minors only. */
    @Column(name = "minor", nullable = false)
    private boolean minor;

    @Column(name = "app_access", nullable = false)
    private boolean appAccess;

    /** Account of the member while they have app access. */
    @Column(name = "user_id")
    private UUID userId;

    /** FAMILY flat membership that grants the app access. */
    @Column(name = "access_membership_id")
    private UUID accessMembershipId;

    @Column(name = "created_by")
    private UUID createdBy;

    public FamilyRelation relationCode() {
        return FamilyRelation.parse(relation);
    }
}
