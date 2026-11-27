package com.mygateapp.safety.repository;

import com.mygateapp.safety.entity.EmergencyAlertEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EmergencyAlertEventRepository extends JpaRepository<EmergencyAlertEvent, UUID> {

    List<EmergencyAlertEvent> findByAlertIdOrderByOccurredAtAsc(UUID alertId);
}
