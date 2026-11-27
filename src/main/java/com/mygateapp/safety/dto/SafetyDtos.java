package com.mygateapp.safety.dto;

import com.mygateapp.common.dto.Refs;
import com.mygateapp.safety.entity.EmergencyAlert;
import com.mygateapp.safety.entity.GatePass;
import com.mygateapp.safety.entity.KidExitPass;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Gate passes, kid exit passes and emergency alerts. Shapes match the Flutter DTOs. */
public final class SafetyDtos {

    private SafetyDtos() {
    }

    /** A person shown with a phone number (resident who created the item, guard who acknowledged an SOS). */
    public record PersonRef(String name, String mobile) {
    }

    public enum PassScope { CURRENT, PAST }

    // --------------------------------------------------------------- gate passes

    public record GatePassItemDto(
            @NotBlank(message = "Name each item") @Size(min = 2, max = 60, message = "Item names must be 2-60 characters") String name,
            @Min(value = 1, message = "Quantity must be 1-99") @Max(value = 99, message = "Quantity must be 1-99") int quantity) {
    }

    public record CarrierDto(
            @NotBlank(message = "Who is carrying the items?")
            @Size(min = 2, max = 60, message = "The carrier's name must be 2-60 characters") String name,
            @Schema(example = "9890011223") String mobile) {
    }

    public record CreateGatePassRequest(
            @NotNull(message = "flatId is required") UUID flatId,
            @NotNull(message = "Choose a purpose") GatePass.Purpose purpose,
            @NotNull(message = "Add the items") @Size(min = 1, max = 20, message = "Add 1-20 items") List<@Valid GatePassItemDto> items,
            @NotNull(message = "Who is carrying the items?") @Valid CarrierDto carrier,
            @Schema(example = "MH12 KT 4410") String vehicleNumber,
            @NotNull(message = "Choose the start time") Instant validFrom,
            @NotNull(message = "Choose the end time") Instant validUntil) {
    }

    public record ReasonRequest(@Size(max = 200, message = "Keep the reason under 200 characters") String reason) {
    }

    public record GatePassResponse(
            UUID id,
            String code,
            Refs.FlatRef flat,
            GatePass.Purpose purpose,
            List<GatePassItemDto> items,
            PersonRef carrier,
            String vehicleNumber,
            Instant validFrom,
            Instant validUntil,
            GatePass.Status status,
            PersonRef createdBy,
            Instant createdAt,
            Instant checkedAt,
            String checkedBy,
            Refs.GateRef gate,
            String rejectionReason,
            List<Refs.TimelineEvent> history) {
    }

    // ------------------------------------------------------------- kid passes

    public record CreateKidPassRequest(
            @NotNull(message = "flatId is required") UUID flatId,
            @NotNull(message = "Choose the child") UUID childMemberId,
            @NotNull(message = "Choose the start time") Instant validFrom,
            @NotNull(message = "Choose the end time") Instant validUntil,
            @Size(max = 80, message = "Keep this under 80 characters") String companion,
            @Size(max = 80, message = "Keep this under 80 characters") String note) {
    }

    public record ChildRef(UUID memberId, String name) {
    }

    public record KidPassResponse(
            UUID id,
            Refs.FlatRef flat,
            ChildRef child,
            Instant validFrom,
            Instant validUntil,
            KidExitPass.Status status,
            PersonRef createdBy,
            Instant createdAt,
            String companion,
            String note,
            Instant exitAt,
            Refs.GateRef exitGate,
            String exitRecordedBy,
            Instant returnAt,
            String returnRecordedBy,
            List<Refs.TimelineEvent> history) {
    }

    // -------------------------------------------------------- emergency alerts

    public record RaiseAlertRequest(
            @NotNull(message = "Choose what kind of emergency") EmergencyAlert.Category category,
            @NotNull(message = "flatId is required") UUID flatId,
            @Size(max = 200, message = "Keep the note under 200 characters") String note) {
    }

    public record NoteRequest(@Size(max = 200, message = "Keep the note under 200 characters") String note) {
    }

    public record EmergencyAlertResponse(
            UUID id,
            EmergencyAlert.Category category,
            EmergencyAlert.Status status,
            Refs.FlatRef flat,
            PersonRef raisedBy,
            Instant raisedAt,
            String note,
            PersonRef acknowledgedBy,
            Instant acknowledgedAt,
            Instant closedAt,
            String closingNote,
            List<String> notifiedFamily,
            List<Refs.TimelineEvent> history) {
    }
}
