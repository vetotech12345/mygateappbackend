package com.mygateapp.amenities.repository;

import com.mygateapp.amenities.entity.Amenity;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AmenityRepository extends JpaRepository<Amenity, UUID> {

    /** Bookings of one amenity are made while holding this lock, so two flats never take the same slot. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Amenity a WHERE a.id = :id")
    Optional<Amenity> findByIdForUpdate(@Param("id") UUID id);

    /** Open amenities first, then by name. */
    @Query("SELECT a FROM Amenity a WHERE a.societyId = :societyId ORDER BY a.active DESC, a.name ASC")
    List<Amenity> findBySociety(@Param("societyId") UUID societyId);

    boolean existsBySocietyIdAndNameIgnoreCase(UUID societyId, String name);

    boolean existsBySocietyIdAndNameIgnoreCaseAndIdNot(UUID societyId, String name, UUID id);
}
