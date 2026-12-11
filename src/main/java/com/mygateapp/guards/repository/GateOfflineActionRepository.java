package com.mygateapp.guards.repository;

import com.mygateapp.guards.entity.GateOfflineAction;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GateOfflineActionRepository extends JpaRepository<GateOfflineAction, UUID> {

    Optional<GateOfflineAction> findByGuardIdAndClientActionId(UUID guardId, String clientActionId);

    Page<GateOfflineAction> findBySocietyId(UUID societyId, Pageable pageable);

    Page<GateOfflineAction> findBySocietyIdAndOutcome(UUID societyId, GateOfflineAction.Outcome outcome, Pageable pageable);
}
