package com.mygateapp.safety.repository;

import com.mygateapp.safety.entity.KidPassEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface KidPassEventRepository extends JpaRepository<KidPassEvent, UUID> {

    List<KidPassEvent> findByKidPassIdOrderByOccurredAtAsc(UUID kidPassId);
}
