package com.mygateapp.complaints.repository;

import com.mygateapp.complaints.entity.ComplaintComment;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ComplaintCommentRepository extends JpaRepository<ComplaintComment, UUID> {

    List<ComplaintComment> findByComplaintIdOrderByMessageNoAsc(UUID complaintId);

    /** Messages after {@code after}, oldest first; internal notes only when {@code internal} is true. */
    @Query("""
            SELECT c FROM ComplaintComment c
            WHERE c.complaintId = :complaintId AND c.messageNo > :after AND (:internal = true OR c.internal = false)
            ORDER BY c.messageNo ASC""")
    List<ComplaintComment> findAfter(@Param("complaintId") UUID complaintId, @Param("after") int after,
                                     @Param("internal") boolean internal, Pageable page);

    /** Messages before {@code before}, newest first; internal notes only when {@code internal} is true. */
    @Query("""
            SELECT c FROM ComplaintComment c
            WHERE c.complaintId = :complaintId AND c.messageNo < :before AND (:internal = true OR c.internal = false)
            ORDER BY c.messageNo DESC""")
    List<ComplaintComment> findBefore(@Param("complaintId") UUID complaintId, @Param("before") int before,
                                      @Param("internal") boolean internal, Pageable page);

    /** The newest message number (0 when there is none); internal notes count only when {@code internal} is true. */
    @Query("""
            SELECT COALESCE(MAX(c.messageNo), 0) FROM ComplaintComment c
            WHERE c.complaintId = :complaintId AND (:internal = true OR c.internal = false)""")
    int lastNumber(@Param("complaintId") UUID complaintId, @Param("internal") boolean internal);

    Optional<ComplaintComment> findByComplaintIdAndAuthorIdAndClientId(UUID complaintId, UUID authorId, UUID clientId);
}
