package com.mygateapp.society.repository;

import com.mygateapp.security.Role;
import com.mygateapp.society.entity.SocietyMembership;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SocietyMembershipRepository extends JpaRepository<SocietyMembership, UUID> {

    Optional<SocietyMembership> findBySocietyIdAndUserIdAndRoleCode(UUID societyId, UUID userId, String roleCode);

    List<SocietyMembership> findByUserIdOrderByCreatedAt(UUID userId);

    List<SocietyMembership> findBySocietyIdAndRoleCodeAndStatus(UUID societyId, String roleCode, SocietyMembership.Status status);

    List<SocietyMembership> findBySocietyIdAndRoleCode(UUID societyId, String roleCode);

    boolean existsByUserIdAndStatusIn(UUID userId, List<SocietyMembership.Status> statuses);

    long countBySocietyIdAndRoleCodeAndStatus(UUID societyId, String roleCode, SocietyMembership.Status status);

    long countByRoleCodeAndStatus(String roleCode, SocietyMembership.Status status);

    // System-role shortcuts

    default Optional<SocietyMembership> findBySocietyIdAndUserIdAndRole(UUID societyId, UUID userId, Role role) {
        return findBySocietyIdAndUserIdAndRoleCode(societyId, userId, role.name());
    }

    default List<SocietyMembership> findBySocietyIdAndRoleAndStatus(UUID societyId, Role role, SocietyMembership.Status status) {
        return findBySocietyIdAndRoleCodeAndStatus(societyId, role.name(), status);
    }

    default List<SocietyMembership> findBySocietyIdAndRole(UUID societyId, Role role) {
        return findBySocietyIdAndRoleCode(societyId, role.name());
    }

    default long countBySocietyIdAndRoleAndStatus(UUID societyId, Role role, SocietyMembership.Status status) {
        return countBySocietyIdAndRoleCodeAndStatus(societyId, role.name(), status);
    }

    default long countByRoleAndStatus(Role role, SocietyMembership.Status status) {
        return countByRoleCodeAndStatus(role.name(), status);
    }
}
