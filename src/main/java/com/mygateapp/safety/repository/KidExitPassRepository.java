package com.mygateapp.safety.repository;

import com.mygateapp.safety.entity.KidExitPass;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface KidExitPassRepository extends JpaRepository<KidExitPass, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM KidExitPass p WHERE p.id = :id")
    Optional<KidExitPass> findByIdForUpdate(@Param("id") UUID id);

    /** A current (ACTIVE or EXITED) pass of the child that overlaps [from, until). */
    @Query("""
            SELECT COUNT(p) > 0 FROM KidExitPass p
            WHERE p.childMemberId = :childId
              AND p.status IN (com.mygateapp.safety.entity.KidExitPass.Status.ACTIVE,
                               com.mygateapp.safety.entity.KidExitPass.Status.EXITED)
              AND p.validFrom < :until AND p.validUntil > :from
            """)
    boolean existsOverlapping(@Param("childId") UUID childId, @Param("from") Instant from, @Param("until") Instant until);

    /** ACTIVE and EXITED passes: overdue, out, valid now, later. */
    @Query(value = """
            SELECT p FROM KidExitPass p
            WHERE p.societyId = :societyId
              AND p.status IN (com.mygateapp.safety.entity.KidExitPass.Status.ACTIVE,
                               com.mygateapp.safety.entity.KidExitPass.Status.EXITED)
              AND (:restrict = false OR p.flat.id IN :flatIds)
            ORDER BY CASE
                WHEN p.status = com.mygateapp.safety.entity.KidExitPass.Status.EXITED AND p.validUntil < :now THEN 0
                WHEN p.status = com.mygateapp.safety.entity.KidExitPass.Status.EXITED THEN 1
                WHEN p.validFrom <= :now THEN 2
                ELSE 3 END,
                p.validFrom, p.createdAt
            """, countQuery = """
            SELECT COUNT(p) FROM KidExitPass p
            WHERE p.societyId = :societyId
              AND p.status IN (com.mygateapp.safety.entity.KidExitPass.Status.ACTIVE,
                               com.mygateapp.safety.entity.KidExitPass.Status.EXITED)
              AND (:restrict = false OR p.flat.id IN :flatIds)
            """)
    Page<KidExitPass> findCurrent(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                                  @Param("flatIds") Collection<UUID> flatIds, @Param("now") Instant now, Pageable pageable);

    /** Returned, cancelled and expired passes, most recently changed first. */
    @Query(value = """
            SELECT p FROM KidExitPass p
            WHERE p.societyId = :societyId
              AND p.status IN (com.mygateapp.safety.entity.KidExitPass.Status.RETURNED,
                               com.mygateapp.safety.entity.KidExitPass.Status.CANCELLED,
                               com.mygateapp.safety.entity.KidExitPass.Status.EXPIRED)
              AND (:restrict = false OR p.flat.id IN :flatIds)
            ORDER BY p.updatedAt DESC
            """, countQuery = """
            SELECT COUNT(p) FROM KidExitPass p
            WHERE p.societyId = :societyId
              AND p.status IN (com.mygateapp.safety.entity.KidExitPass.Status.RETURNED,
                               com.mygateapp.safety.entity.KidExitPass.Status.CANCELLED,
                               com.mygateapp.safety.entity.KidExitPass.Status.EXPIRED)
              AND (:restrict = false OR p.flat.id IN :flatIds)
            """)
    Page<KidExitPass> findPast(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                               @Param("flatIds") Collection<UUID> flatIds, Pageable pageable);

    @Query("""
            SELECT p.id FROM KidExitPass p
            WHERE p.status = com.mygateapp.safety.entity.KidExitPass.Status.ACTIVE AND p.validUntil < :now
            """)
    List<UUID> findExpiredIds(@Param("now") Instant now);
}
