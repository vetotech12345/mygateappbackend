package com.mygateapp.community.repository;

import com.mygateapp.community.entity.Poll;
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

public interface PollRepository extends JpaRepository<Poll, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Poll p WHERE p.id = :id")
    Optional<Poll> findByIdForUpdate(@Param("id") UUID id);

    /** Open polls, closing soonest first. */
    @Query(value = """
            SELECT p FROM Poll p WHERE p.societyId = :societyId AND p.closedEarlyAt IS NULL AND p.closesAt > :now
            ORDER BY p.closesAt ASC, p.createdAt ASC
            """, countQuery = """
            SELECT COUNT(p) FROM Poll p WHERE p.societyId = :societyId AND p.closedEarlyAt IS NULL AND p.closesAt > :now
            """)
    Page<Poll> findOpen(@Param("societyId") UUID societyId, @Param("now") Instant now, Pageable pageable);

    /** Closed polls, most recently closed first. */
    @Query(value = """
            SELECT p FROM Poll p WHERE p.societyId = :societyId AND (p.closedEarlyAt IS NOT NULL OR p.closesAt <= :now)
            ORDER BY COALESCE(p.closedEarlyAt, p.closesAt) DESC, p.createdAt DESC
            """, countQuery = """
            SELECT COUNT(p) FROM Poll p WHERE p.societyId = :societyId AND (p.closedEarlyAt IS NOT NULL OR p.closesAt <= :now)
            """)
    Page<Poll> findClosed(@Param("societyId") UUID societyId, @Param("now") Instant now, Pageable pageable);
}
