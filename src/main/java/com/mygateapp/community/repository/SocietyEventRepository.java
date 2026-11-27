package com.mygateapp.community.repository;

import com.mygateapp.community.entity.SocietyEvent;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SocietyEventRepository extends JpaRepository<SocietyEvent, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM SocietyEvent e WHERE e.id = :id")
    Optional<SocietyEvent> findByIdForUpdate(@Param("id") UUID id);

    /** Events that have not ended, soonest first. */
    @Query(value = """
            SELECT e FROM SocietyEvent e WHERE e.societyId = :societyId AND e.endsAt > :now
            ORDER BY e.startsAt ASC, e.createdAt ASC
            """, countQuery = "SELECT COUNT(e) FROM SocietyEvent e WHERE e.societyId = :societyId AND e.endsAt > :now")
    Page<SocietyEvent> findUpcoming(@Param("societyId") UUID societyId, @Param("now") Instant now, Pageable pageable);

    /** Events that are over, most recent first. */
    @Query(value = """
            SELECT e FROM SocietyEvent e WHERE e.societyId = :societyId AND e.endsAt <= :now
            ORDER BY e.startsAt DESC, e.createdAt DESC
            """, countQuery = "SELECT COUNT(e) FROM SocietyEvent e WHERE e.societyId = :societyId AND e.endsAt <= :now")
    Page<SocietyEvent> findPast(@Param("societyId") UUID societyId, @Param("now") Instant now, Pageable pageable);
}
