package com.mygateapp.parcels.dto;

import com.mygateapp.common.dto.Refs;
import com.mygateapp.parcels.entity.Parcel;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ParcelDtos {

    private ParcelDtos() {
    }

    /** PENDING: still at the desk (or in a locker). HISTORY: collected or returned. */
    public enum Scope { PENDING, HISTORY }

    @Schema(description = "A guard logs a parcel left at the security desk for a flat")
    public record ReceiveRequest(
            @NotNull(message = "Select the flat") UUID flatId,
            @Schema(example = "Amazon") @NotBlank(message = "Enter the courier or shop")
            @Size(max = 60, message = "Keep the courier name under 60 characters") String courier,
            @Min(value = 1, message = "At least 1 package") @Max(value = 20, message = "At most 20 packages") Integer packageCount,
            @Schema(example = "Large box, fragile")
            @Size(max = 200, message = "Keep the description under 200 characters") String description) {
    }

    @Schema(description = "The guard hands a parcel over: the code the resident shows, and optionally who took it")
    public record HandoverRequest(
            @Schema(example = "482913") String code,
            @Schema(example = "Priya (daughter)")
            @Size(max = 60, message = "Keep the name under 60 characters") String collectedBy) {
    }

    @Schema(description = "The guard gives a parcel back to the courier")
    public record ReturnRequest(
            @Schema(example = "Wrong flat on the label")
            @Size(max = 200, message = "Keep the reason under 200 characters") String reason) {
    }

    /**
     * A parcel. {@code collectionCode} is filled only for the flat's residents while the parcel waits and its code is
     * usable; guards and the office never receive it. {@code codeBlocked}: too many wrong codes were tried, a resident
     * must get a new code.
     */
    public record ParcelResponse(
            UUID id,
            Refs.FlatRef flat,
            @Schema(description = "The gate whose desk keeps the parcel") Refs.GateRef gate,
            String courier,
            int packageCount,
            String description,
            Parcel.Status status,
            Parcel.Storage storage,
            String lockerRef,
            Instant receivedAt,
            @Schema(description = "The guard who took it in") String receivedBy,
            @Schema(description = "The delivery the resident asked to leave at the gate, if it came that way") UUID deliveryId,
            @Schema(example = "482913") String collectionCode,
            boolean codeBlocked,
            @Schema(description = "When it was collected or returned") Instant closedAt,
            @Schema(description = "The guard who handed it over or returned it") String closedBy,
            Refs.GateRef closedGate,
            @Schema(description = "Who took it, as the guard noted it") String collectedBy,
            String returnReason,
            List<Refs.TimelineEvent> history) {
    }
}
