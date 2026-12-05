package com.mygateapp.society.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * "User holds role X in society Y". Resident flats and guard details live in their own tables. The role is a code from
 * {@code roles} (V13): one of the system roles or a template / custom administrative role.
 */
@Entity
@Table(name = "society_memberships")
@Getter
@Setter
public class SocietyMembership extends VersionedEntity {

    public enum Status { PENDING, ACTIVE, INACTIVE }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "role_code", nullable = false, length = 40)
    private String roleCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "assigned_by")
    private UUID assignedBy;

    public void setRole(Role role) {
        this.roleCode = role.name();
    }

    public boolean is(Role role) {
        return role.name().equals(roleCode);
    }
}
