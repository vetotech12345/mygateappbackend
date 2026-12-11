package com.mygateapp.visitors.dto;

import com.mygateapp.common.dto.Refs;
import com.mygateapp.common.gate.MovementStatus;
import com.mygateapp.users.dto.UserDtos;
import com.mygateapp.visitors.enums.VisitorEnums;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class VisitorDtos {

    public static final String VEHICLE_PATTERN = "^$|^[A-Za-z0-9 -]{4,13}$";

    private VisitorDtos() {
    }

    @Schema(description = "Walk-in visitor registered by a guard. The gate comes from the guard's assignment.")
    public record CreateVisitorRequest(
            @Schema(example = "Vikram Iyer") @NotBlank(message = "Name is required")
            @Size(min = 2, max = 60, message = "Name must be 2-60 characters")
            @Pattern(regexp = UserDtos.NAME_PATTERN, message = "Name can only contain letters") String name,
            @Schema(example = "9822011122") @NotBlank(message = "Enter a mobile number") String mobile,
            @NotNull(message = "Visitor type is required") VisitorEnums.VisitorType type,
            @NotNull(message = "Select a destination flat") UUID flatId,
            @Schema(example = "Family visit") @NotBlank(message = "Purpose is required")
            @Size(max = 120, message = "Purpose must be under 120 characters") String purpose,
            @Pattern(regexp = VEHICLE_PATTERN, message = "Enter a valid vehicle number") String vehicleNumber,
            @Min(1) @Max(20) Integer guestCount,
            @Size(max = 200) String notes) {
    }

    @Schema(description = "Pre-approval (pass) created by a resident; the response contains a 6-digit passCode and a "
            + "signed qrCode to share. entryMode SINGLE (default) lets the visitor in once; MULTIPLE again and again "
            + "inside the window, at most maxEntries times (omit for no limit).")
    public record InviteVisitorRequest(
            @NotBlank(message = "Name is required") @Size(min = 2, max = 60, message = "Name must be 2-60 characters")
            @Pattern(regexp = UserDtos.NAME_PATTERN, message = "Name can only contain letters") String name,
            @NotBlank(message = "Enter a mobile number") String mobile,
            @NotNull(message = "Visitor type is required") VisitorEnums.VisitorType type,
            @NotNull(message = "Select a flat") UUID flatId,
            @NotBlank(message = "Purpose is required") @Size(max = 120) String purpose,
            @NotNull(message = "validFrom is required") Instant validFrom,
            @NotNull(message = "validUntil is required") Instant validUntil,
            @Min(1) @Max(20) Integer guestCount,
            @Pattern(regexp = VEHICLE_PATTERN, message = "Enter a valid vehicle number") String vehicleNumber,
            VisitorEnums.EntryMode entryMode,
            @Min(value = 2, message = "A pass for several entries allows at least 2")
            @Max(value = 100, message = "A pass allows at most 100 entries") Integer maxEntries,
            @Schema(description = "Recurring pass: the days it can be used, e.g. [MONDAY, WEDNESDAY]. Needs dailyStart and "
                    + "dailyEnd; makes the pass one for several entries; the dates can span up to 90 days")
            @Size(max = 7) Set<@NotNull DayOfWeek> recurrenceDays,
            @Schema(description = "Recurring pass: the time visits can start each day, society time", example = "16:00")
            LocalTime dailyStart,
            @Schema(description = "Recurring pass: the time visits must start by each day, society time", example = "18:00")
            LocalTime dailyEnd) {
    }

    public record RejectRequest(@Size(max = 200, message = "Reason must be under 200 characters") String reason) {
    }

    @Schema(description = "Either the 6-digit passCode the visitor tells the guard, or the qrCode the guard scanned.")
    public record VerifyPassRequest(
            @Pattern(regexp = "^\\d{6}$", message = "Enter the 6-digit invite code") String passCode,
            @Size(max = 200, message = "This QR code is not a SafeGate pass") String qrCode) {
    }

    /** Matches the Flutter {@code VisitorDto} plus the precise approval / movement fields. */
    public record VisitorResponse(
            UUID id,
            String name,
            String mobile,
            VisitorEnums.VisitorType type,
            String photoUrl,
            Refs.FlatRef flat,
            Refs.GateRef gate,
            String purpose,
            VisitorEnums.DisplayStatus status,
            VisitorEnums.ApprovalStatus approvalStatus,
            MovementStatus movementStatus,
            VisitorEnums.Source source,
            Instant requestedAt,
            Instant decidedAt,
            String decidedBy,
            String rejectionReason,
            Instant entryAt,
            Instant exitAt,
            String vehicleNumber,
            String createdBy,
            String passCode,
            Instant validFrom,
            Instant validUntil,
            int guestCount,
            String notes,
            List<Refs.TimelineEvent> history,
            @Schema(description = "Passes: SINGLE (one entry) or MULTIPLE") VisitorEnums.EntryMode entryMode,
            @Schema(description = "MULTIPLE passes: most entries allowed; null = no limit") Integer maxEntries,
            int entriesUsed,
            @Schema(description = "Passes: entries still allowed; null = no limit") Integer entriesLeft,
            @Schema(description = "Signed QR payload of the pass; only for residents of the flat. null for passes "
                    + "created before QR codes, walk-ins and visits") String qrCode,
            @Schema(description = "A visit made with a multiple-entry pass: the pass") UUID passId,
            @Schema(description = "Recurring passes: the days, in week order; null otherwise") List<DayOfWeek> recurrenceDays,
            @Schema(description = "Recurring passes: the daily window, society time") LocalTime dailyStart,
            LocalTime dailyEnd) {
    }
}
