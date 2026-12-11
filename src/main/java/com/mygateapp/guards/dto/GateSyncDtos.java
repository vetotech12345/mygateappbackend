package com.mygateapp.guards.dto;

import com.mygateapp.guards.entity.GateOfflineAction;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Guard offline mode (V21): exits recorded on the gate phone without network, sent in batches. */
public final class GateSyncDtos {

    private GateSyncDtos() {
    }

    public record SyncRequest(
            @NotEmpty(message = "Send at least one action")
            @Size(max = 100, message = "Send at most 100 actions at a time")
            List<@Valid @NotNull OfflineAction> actions) {
    }

    @Schema(description = "One exit recorded on the phone while it was offline")
    public record OfflineAction(
            @Schema(description = "Made on the phone, unique per guard; sending it again changes nothing",
                    example = "9f1c2d3e-4b5a-6789-abcd-ef0123456789")
            @NotNull(message = "clientActionId is required")
            @Pattern(regexp = "^[A-Za-z0-9_-]{8,64}$", message = "clientActionId must be 8-64 letters, digits, - or _")
            String clientActionId,
            @NotNull(message = "type is required") GateOfflineAction.ActionType type,
            @Schema(description = "The visitor, delivery or domestic help id") @NotNull(message = "targetId is required")
            UUID targetId,
            @Schema(description = "When the guard recorded it on the phone. At most 24 hours ago; a time in the future "
                    + "(phone clock ahead) is applied as now") @NotNull(message = "occurredAt is required")
            Instant occurredAt) {
    }

    @Schema(description = "Results in the order of the request")
    public record SyncResponse(List<ActionResult> results) {
    }

    public record ActionResult(
            String clientActionId,
            GateOfflineAction.Outcome outcome,
            @Schema(description = "true when this action had been received before (the stored result is returned)")
            boolean duplicate,
            @Schema(description = "Time the exit was recorded at; null when rejected") Instant appliedAt,
            @Schema(description = "REJECTED only: why, e.g. OFFLINE_ACTION_TOO_OLD, VISITOR_NOT_INSIDE") String code,
            String message) {

        public static ActionResult of(GateOfflineAction action, boolean duplicate) {
            return new ActionResult(action.getClientActionId(), action.getOutcome(), duplicate, action.getAppliedAt(),
                    action.getErrorCode(), action.getMessage());
        }
    }

    @Schema(description = "An exit recorded offline at a gate, for the society office")
    public record OfflineActionResponse(
            UUID id,
            GateOfflineAction.ActionType type,
            UUID targetId,
            UUID guardId,
            String guardName,
            UUID gateId,
            Instant occurredAt,
            Instant appliedAt,
            Instant receivedAt,
            GateOfflineAction.Outcome outcome,
            String code,
            String message) {

        public static OfflineActionResponse of(GateOfflineAction a) {
            return new OfflineActionResponse(a.getId(), a.getActionType(), a.getTargetId(), a.getGuardId(), a.getGuardName(),
                    a.getGateId(), a.getOccurredAt(), a.getAppliedAt(), a.getReceivedAt(), a.getOutcome(), a.getErrorCode(),
                    a.getMessage());
        }
    }
}
