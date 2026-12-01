package com.mygateapp.amenities.dto;

import com.mygateapp.amenities.entity.AmenityBooking;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.parking.dto.ParkingRefs.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/** Wire format of Flutter {@code docs/AMENITY_BILLING_API.md} "Amenities". */
public final class AmenityDtos {

    private AmenityDtos() {
    }

    /** UPCOMING: pending or confirmed and not over, soonest first. PAST: everything else, newest first. */
    public enum BookingScope { UPCOMING, PAST }

    // ------------------------------------------------------------------ amenities

    public record AmenityResponse(
            UUID id,
            String name,
            String description,
            String location,
            @Schema(example = "09:00") LocalTime opensAt,
            @Schema(example = "21:00") LocalTime closesAt,
            int slotMinutes,
            int maxGuests,
            int maxAdvanceDays,
            Money fee,
            boolean requiresApproval,
            int cancelCutoffMinutes,
            List<String> rules,
            boolean active) {
    }

    /** Society office: create or replace an amenity. */
    public record AmenityRequest(
            @NotBlank(message = "Name the amenity") @Size(max = 60, message = "Keep the name under 60 characters") String name,
            @Size(max = 500, message = "Keep the description under 500 characters") String description,
            @Size(max = 80, message = "Keep the location under 80 characters") String location,
            @NotNull(message = "Set the opening time") @Schema(example = "09:00") LocalTime opensAt,
            @NotNull(message = "Set the closing time") @Schema(example = "21:00") LocalTime closesAt,
            @NotNull(message = "Set the slot length")
            @Min(value = 15, message = "A slot is 15 minutes to 12 hours") @Max(value = 720, message = "A slot is 15 minutes to 12 hours")
            Integer slotMinutes,
            @NotNull(message = "Set the most people per booking")
            @Min(value = 1, message = "Allow 1-500 people") @Max(value = 500, message = "Allow 1-500 people") Integer maxGuests,
            @NotNull(message = "Set how far ahead residents can book")
            @Min(value = 0, message = "Allow 0-90 days") @Max(value = 90, message = "Allow 0-90 days") Integer maxAdvanceDays,
            @DecimalMin(value = "0.00", message = "The fee cannot be negative")
            @Digits(integer = 10, fraction = 2, message = "Use at most 2 decimal places") BigDecimal fee,
            Boolean requiresApproval,
            @Min(value = 0, message = "Allow 0 minutes to 7 days") @Max(value = 10080, message = "Allow 0 minutes to 7 days")
            Integer cancelCutoffMinutes,
            @Size(max = 10, message = "Add at most 10 rules")
            List<@NotBlank(message = "Rules cannot be empty") @Size(max = 120, message = "Keep each rule under 120 characters") String> rules,
            Boolean active) {
    }

    public record SlotResponse(Instant startsAt, Instant endsAt, boolean available, boolean bookedByMe) {
    }

    // ------------------------------------------------------------------- bookings

    public record AmenityRef(UUID id, String name) {
    }

    public record BookingResponse(
            UUID id,
            AmenityRef amenity,
            Refs.FlatRef flat,
            Instant startsAt,
            Instant endsAt,
            int guests,
            AmenityBooking.View status,
            Money fee,
            int cancelCutoffMinutes,
            String note,
            String rejectionReason,
            Refs.UserRef bookedBy,
            Instant createdAt) {
    }

    public record CreateBookingRequest(
            @NotNull(message = "amenityId is required") UUID amenityId,
            @NotNull(message = "flatId is required") UUID flatId,
            @NotNull(message = "Pick a slot") Instant startsAt,
            @NotNull(message = "Pick a slot") Instant endsAt,
            @NotNull(message = "How many people are coming?") Integer guests,
            String note) {
    }

    public record RejectRequest(
            @NotBlank(message = "Say why the booking is rejected")
            @Size(max = 200, message = "Keep the reason under 200 characters") String reason) {
    }
}
