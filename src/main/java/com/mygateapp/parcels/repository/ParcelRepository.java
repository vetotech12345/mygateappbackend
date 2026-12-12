package com.mygateapp.parcels.repository;

import com.mygateapp.parcels.entity.Parcel;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ParcelRepository extends JpaRepository<Parcel, UUID>, JpaSpecificationExecutor<Parcel> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Parcel p WHERE p.id = :id")
    Optional<Parcel> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByDeliveryId(UUID deliveryId);

    /** Lists load the flat, its tower, the gates and the guards with the parcels instead of one by one. */
    @Override
    @EntityGraph(attributePaths = {"flat", "flat.tower", "flat.wing", "gate", "receivedBy", "closedBy", "closedGate"})
    Page<Parcel> findAll(Specification<Parcel> spec, Pageable pageable);
}
