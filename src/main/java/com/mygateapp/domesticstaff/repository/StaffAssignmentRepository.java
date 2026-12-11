package com.mygateapp.domesticstaff.repository;

import com.mygateapp.domesticstaff.entity.StaffFlatAssignment;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StaffAssignmentRepository extends JpaRepository<StaffFlatAssignment, UUID> {

    @Query("""
            SELECT a FROM StaffFlatAssignment a JOIN FETCH a.flat f JOIN FETCH f.tower LEFT JOIN FETCH f.wing
            WHERE a.staffId IN :staffIds AND a.active = true
            """)
    List<StaffFlatAssignment> findActiveForStaff(@Param("staffIds") Collection<UUID> staffIds);

    @Query("SELECT COUNT(a) > 0 FROM StaffFlatAssignment a WHERE a.staffId = :staffId AND a.active = true AND a.flat.id IN :flatIds")
    boolean isAssignedToAny(@Param("staffId") UUID staffId, @Param("flatIds") Collection<UUID> flatIds);

    @Query("SELECT a FROM StaffFlatAssignment a WHERE a.staffId = :staffId AND a.flat.id = :flatId AND a.active = true")
    Optional<StaffFlatAssignment> findActive(@Param("staffId") UUID staffId, @Param("flatId") UUID flatId);

    @Query("SELECT COUNT(a) > 0 FROM StaffFlatAssignment a WHERE a.staffId = :staffId AND a.active = true")
    boolean hasActive(@Param("staffId") UUID staffId);

    @Query("SELECT COUNT(a) FROM StaffFlatAssignment a WHERE a.flat.id = :flatId AND a.active = true")
    long countActiveForFlat(@Param("flatId") UUID flatId);

    /** People a user linked to flats since {@code since} (a resident's daily limit). */
    long countByAssignedByAndAssignedAtAfter(UUID assignedBy, Instant since);
}
