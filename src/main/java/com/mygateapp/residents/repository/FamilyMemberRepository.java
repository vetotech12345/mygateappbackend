package com.mygateapp.residents.repository;

import com.mygateapp.residents.entity.FamilyMember;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FamilyMemberRepository extends JpaRepository<FamilyMember, UUID> {

    List<FamilyMember> findByFlatMembershipIdInOrderByCreatedAt(Collection<UUID> membershipIds);

    long countByFlatMembershipId(UUID membershipId);

    /** Family members of the flat whose "added under" membership is still active, oldest first. */
    @Query("""
            SELECT f FROM FamilyMember f
            WHERE f.flatId = :flatId
              AND EXISTS (SELECT 1 FROM FlatMembership m WHERE m.id = f.flatMembershipId
                          AND m.status = com.mygateapp.residents.entity.FlatMembership.Status.ACTIVE)
            ORDER BY f.createdAt
            """)
    List<FamilyMember> findVisibleForFlat(@Param("flatId") UUID flatId);

    /** Visible family members of several flats (SOS notifications). */
    @Query("""
            SELECT f FROM FamilyMember f
            WHERE f.flatId IN :flatIds
              AND EXISTS (SELECT 1 FROM FlatMembership m WHERE m.id = f.flatMembershipId
                          AND m.status = com.mygateapp.residents.entity.FlatMembership.Status.ACTIVE)
            ORDER BY f.createdAt
            """)
    List<FamilyMember> findVisibleForFlats(@Param("flatIds") Collection<UUID> flatIds);
}
