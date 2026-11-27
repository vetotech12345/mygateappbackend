package com.mygateapp.safety.repository;

import com.mygateapp.safety.entity.EmergencyAlert;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EmergencyAlertRepository extends JpaRepository<EmergencyAlert, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM EmergencyAlert a WHERE a.id = :id")
    Optional<EmergencyAlert> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByFlatIdAndStatusIn(UUID flatId, Collection<EmergencyAlert.Status> statuses);

    /** Newest first; {@code statuses} selects open, closed or all alerts. */
    @Query(value = """
            SELECT a FROM EmergencyAlert a
            WHERE a.societyId = :societyId AND a.status IN :statuses
              AND (:restrict = false OR a.flat.id IN :flatIds)
            ORDER BY a.raisedAt DESC
            """, countQuery = """
            SELECT COUNT(a) FROM EmergencyAlert a
            WHERE a.societyId = :societyId AND a.status IN :statuses
              AND (:restrict = false OR a.flat.id IN :flatIds)
            """)
    Page<EmergencyAlert> search(@Param("societyId") UUID societyId,
                                @Param("statuses") Collection<EmergencyAlert.Status> statuses,
                                @Param("restrict") boolean restrict, @Param("flatIds") Collection<UUID> flatIds,
                                Pageable pageable);
}
