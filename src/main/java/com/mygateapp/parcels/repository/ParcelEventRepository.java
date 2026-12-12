package com.mygateapp.parcels.repository;

import com.mygateapp.parcels.entity.ParcelEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ParcelEventRepository extends JpaRepository<ParcelEvent, UUID> {

    List<ParcelEvent> findByParcelIdOrderByOccurredAtAsc(UUID parcelId);
}
