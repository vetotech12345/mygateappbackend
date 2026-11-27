package com.mygateapp.safety.repository;

import com.mygateapp.safety.entity.GatePass;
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

public interface GatePassRepository extends JpaRepository<GatePass, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM GatePass p WHERE p.id = :id")
    Optional<GatePass> findByIdForUpdate(@Param("id") UUID id);

    /** The most recent pass with this code in any status, so the guard sees why an old code fails. */
    Optional<GatePass> findFirstBySocietyIdAndCodeOrderByCreatedAtDesc(UUID societyId, String code);

    boolean existsBySocietyIdAndCodeAndStatus(UUID societyId, String code, GatePass.Status status);

    /** ACTIVE passes, the ones valid now first. */
    @Query(value = """
            SELECT p FROM GatePass p
            WHERE p.societyId = :societyId AND p.status = com.mygateapp.safety.entity.GatePass.Status.ACTIVE
              AND (:restrict = false OR p.flat.id IN :flatIds)
            ORDER BY CASE WHEN p.validFrom <= :now THEN 0 ELSE 1 END, p.validFrom, p.createdAt
            """, countQuery = """
            SELECT COUNT(p) FROM GatePass p
            WHERE p.societyId = :societyId AND p.status = com.mygateapp.safety.entity.GatePass.Status.ACTIVE
              AND (:restrict = false OR p.flat.id IN :flatIds)
            """)
    Page<GatePass> findCurrent(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                               @Param("flatIds") Collection<UUID> flatIds, @Param("now") Instant now, Pageable pageable);

    /** Used, rejected, cancelled and expired passes, most recently changed first. */
    @Query(value = """
            SELECT p FROM GatePass p
            WHERE p.societyId = :societyId AND p.status <> com.mygateapp.safety.entity.GatePass.Status.ACTIVE
              AND (:restrict = false OR p.flat.id IN :flatIds)
            ORDER BY p.updatedAt DESC
            """, countQuery = """
            SELECT COUNT(p) FROM GatePass p
            WHERE p.societyId = :societyId AND p.status <> com.mygateapp.safety.entity.GatePass.Status.ACTIVE
              AND (:restrict = false OR p.flat.id IN :flatIds)
            """)
    Page<GatePass> findPast(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                            @Param("flatIds") Collection<UUID> flatIds, Pageable pageable);

    @Query("""
            SELECT p.id FROM GatePass p
            WHERE p.status = com.mygateapp.safety.entity.GatePass.Status.ACTIVE AND p.validUntil < :now
            """)
    List<UUID> findExpiredIds(@Param("now") Instant now);
}
