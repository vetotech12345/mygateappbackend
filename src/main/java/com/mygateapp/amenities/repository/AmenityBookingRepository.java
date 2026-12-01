package com.mygateapp.amenities.repository;

import com.mygateapp.amenities.entity.AmenityBooking;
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

public interface AmenityBookingRepository extends JpaRepository<AmenityBooking, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM AmenityBooking b WHERE b.id = :id")
    Optional<AmenityBooking> findByIdForUpdate(@Param("id") UUID id);

    /** PENDING / CONFIRMED bookings of the amenity starting in [from, to): the slots that are held. */
    @Query("""
            SELECT b FROM AmenityBooking b
            WHERE b.amenity.id = :amenityId AND b.startsAt >= :from AND b.startsAt < :to
              AND b.status IN (com.mygateapp.amenities.entity.AmenityBooking.Status.PENDING,
                               com.mygateapp.amenities.entity.AmenityBooking.Status.CONFIRMED)
            """)
    List<AmenityBooking> findHeld(@Param("amenityId") UUID amenityId, @Param("from") Instant from,
                                  @Param("to") Instant to);

    @Query("""
            SELECT COUNT(b) > 0 FROM AmenityBooking b
            WHERE b.amenity.id = :amenityId AND b.startsAt = :startsAt
              AND b.status IN (com.mygateapp.amenities.entity.AmenityBooking.Status.PENDING,
                               com.mygateapp.amenities.entity.AmenityBooking.Status.CONFIRMED)
            """)
    boolean isSlotHeld(@Param("amenityId") UUID amenityId, @Param("startsAt") Instant startsAt);

    /** PENDING / CONFIRMED bookings of the flat for the amenity that are not over yet. */
    @Query("""
            SELECT COUNT(b) FROM AmenityBooking b
            WHERE b.amenity.id = :amenityId AND b.flat.id = :flatId AND b.endsAt > :now
              AND b.status IN (com.mygateapp.amenities.entity.AmenityBooking.Status.PENDING,
                               com.mygateapp.amenities.entity.AmenityBooking.Status.CONFIRMED)
            """)
    long countUpcoming(@Param("amenityId") UUID amenityId, @Param("flatId") UUID flatId, @Param("now") Instant now);

    /** PENDING / CONFIRMED bookings whose end is in the future, soonest first. */
    @Query(value = """
            SELECT b FROM AmenityBooking b
            WHERE b.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds) AND b.endsAt > :now
              AND b.status IN (com.mygateapp.amenities.entity.AmenityBooking.Status.PENDING,
                               com.mygateapp.amenities.entity.AmenityBooking.Status.CONFIRMED)
            ORDER BY b.startsAt ASC, b.createdAt ASC
            """, countQuery = """
            SELECT COUNT(b) FROM AmenityBooking b
            WHERE b.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds) AND b.endsAt > :now
              AND b.status IN (com.mygateapp.amenities.entity.AmenityBooking.Status.PENDING,
                               com.mygateapp.amenities.entity.AmenityBooking.Status.CONFIRMED)
            """)
    Page<AmenityBooking> findUpcoming(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                                      @Param("flatIds") Collection<UUID> flatIds, @Param("now") Instant now,
                                      Pageable pageable);

    /** Everything else (over, rejected, cancelled), newest first. */
    @Query(value = """
            SELECT b FROM AmenityBooking b
            WHERE b.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds)
              AND (b.endsAt <= :now
                   OR b.status IN (com.mygateapp.amenities.entity.AmenityBooking.Status.REJECTED,
                                   com.mygateapp.amenities.entity.AmenityBooking.Status.CANCELLED))
            ORDER BY b.startsAt DESC, b.createdAt DESC
            """, countQuery = """
            SELECT COUNT(b) FROM AmenityBooking b
            WHERE b.societyId = :societyId AND (:restrict = false OR b.flat.id IN :flatIds)
              AND (b.endsAt <= :now
                   OR b.status IN (com.mygateapp.amenities.entity.AmenityBooking.Status.REJECTED,
                                   com.mygateapp.amenities.entity.AmenityBooking.Status.CANCELLED))
            """)
    Page<AmenityBooking> findPast(@Param("societyId") UUID societyId, @Param("restrict") boolean restrict,
                                  @Param("flatIds") Collection<UUID> flatIds, @Param("now") Instant now,
                                  Pageable pageable);
}
