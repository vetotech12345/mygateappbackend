package com.mygateapp.guards.entity;

import com.mygateapp.common.IdentifiedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * A gate action recorded on a guard's phone while it had no network and sent later (guard offline mode, V21). Only
 * exits: nothing that lets anyone in can wait for the network.
 */
@Entity
@Table(name = "gate_offline_actions")
@Getter
@Setter
public class GateOfflineAction extends IdentifiedEntity {

    public enum ActionType {
        VISITOR_EXIT,
        DELIVERY_EXIT,
        STAFF_EXIT
    }

    public enum Outcome {
        /** Recorded now, at the time it happened. */
        APPLIED,
        /** Already recorded (an earlier attempt from the phone got through, or another guard recorded it). */
        ALREADY_DONE,
        /** Not recorded: see the error code. The office may need to correct the record. */
        REJECTED
    }

    @Column(name = "society_id", nullable = false, updatable = false)
    private UUID societyId;

    @Column(name = "guard_id", nullable = false, updatable = false)
    private UUID guardId;

    @Column(name = "guard_user_id", nullable = false, updatable = false)
    private UUID guardUserId;

    @Column(name = "guard_name", nullable = false, length = 120)
    private String guardName;

    @Column(name = "client_action_id", nullable = false, length = 64, updatable = false)
    private String clientActionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "action_type", nullable = false, length = 20)
    private ActionType actionType;

    @Column(name = "target_id", nullable = false)
    private UUID targetId;

    @Column(name = "gate_id")
    private UUID gateId;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "applied_at")
    private Instant appliedAt;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", nullable = false, length = 12)
    private Outcome outcome;

    @Column(name = "error_code", length = 60)
    private String errorCode;

    @Column(name = "message", length = 300)
    private String message;
}
