package com.mygateapp.safety.repository;

import com.mygateapp.safety.entity.GatePassEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GatePassEventRepository extends JpaRepository<GatePassEvent, UUID> {

    List<GatePassEvent> findByGatePassIdOrderByOccurredAtAsc(UUID gatePassId);
}
