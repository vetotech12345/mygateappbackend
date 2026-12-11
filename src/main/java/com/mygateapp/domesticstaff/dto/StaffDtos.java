package com.mygateapp.domesticstaff.dto;

import com.mygateapp.common.ActiveStatus;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.domesticstaff.entity.DomesticStaff;
import com.mygateapp.users.dto.UserDtos;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class StaffDtos {

    private StaffDtos() {
    }

    public record StaffRequest(
            @Schema(description = "Defaults to the caller's society (create only)") UUID societyId,
            @Schema(example = "Sunita Devi") @NotBlank(message = "Name is required")
            @Size(min = 2, max = 60, message = "Name must be 2-60 characters")
            @Pattern(regexp = UserDtos.NAME_PATTERN, message = "Name can only contain letters") String name,
            @NotBlank(message = "Mobile number is required") String mobile,
            @NotNull(message = "Category is required") DomesticStaff.Category category,
            @Size(max = 50) List<@NotNull UUID> flatIds,
            @Size(max = 30) String passNumber,
            LocalDate workingSince) {
    }

    /**
     * Matches the Flutter {@code DomesticStaffDto}. Residents see only their own flats in {@code assignedFlats}.
     * The registration fields (V18) describe a resident's registration; for staff the office registered they are
     * APPROVED with no registeredFlat.
     */
    public record StaffResponse(
            UUID id,
            String name,
            String mobile,
            DomesticStaff.Category category,
            String photoUrl,
            List<Refs.FlatRef> assignedFlats,
            boolean inside,
            Instant lastCheckInAt,
            Instant lastCheckOutAt,
            LocalDate workingSince,
            String passNumber,
            ActiveStatus status,
            @Schema(description = "PENDING until the society office approves a resident's registration; only APPROVED "
                    + "people can be ACTIVE and checked in") DomesticStaff.Approval approvalStatus,
            @Schema(description = "The flat a resident registered them for (null: registered by the office)")
            Refs.FlatRef registeredFlat,
            @Schema(description = "Who registered them (residents' registrations)") String registeredBy,
            Instant submittedAt,
            Instant decidedAt,
            @Schema(description = "Why the office rejected the registration (REJECTED only)") String rejectionReason) {
    }

    /** A resident adds domestic help to one of their flats (V18). */
    public record RegistrationRequest(
            @Schema(description = "One of the caller's flats") @NotNull(message = "Select your flat") UUID flatId,
            @Schema(example = "Sunita Devi") @NotBlank(message = "Name is required")
            @Size(min = 2, max = 60, message = "Name must be 2-60 characters")
            @Pattern(regexp = UserDtos.NAME_PATTERN, message = "Name can only contain letters") String name,
            @NotBlank(message = "Mobile number is required") String mobile,
            @NotNull(message = "Category is required") DomesticStaff.Category category,
            @PastOrPresent(message = "Working since can't be in the future") LocalDate workingSince) {
    }

    /** A resident corrects a registration that waits for approval or was rejected (a rejected one is resubmitted). */
    public record RegistrationUpdate(
            @Schema(example = "Sunita Devi") @NotBlank(message = "Name is required")
            @Size(min = 2, max = 60, message = "Name must be 2-60 characters")
            @Pattern(regexp = UserDtos.NAME_PATTERN, message = "Name can only contain letters") String name,
            @NotBlank(message = "Mobile number is required") String mobile,
            @NotNull(message = "Category is required") DomesticStaff.Category category,
            @PastOrPresent(message = "Working since can't be in the future") LocalDate workingSince) {
    }

    public enum RegistrationOutcome {
        /** Someone new to the society: the registration waits for the society office. */
        SUBMITTED,
        /** The society already approved this person: they are linked to the flat now. */
        LINKED,
        /** Someone else registered this person and the office has not decided yet: the flat joins that registration. */
        LINKED_PENDING,
        /** Already linked to the flat: nothing changed. */
        ALREADY_ADDED
    }

    /** {@code staff} is the stored person: for LINKED it shows the name the society registered. */
    public record RegistrationResult(RegistrationOutcome outcome, StaffResponse staff) {
    }

    /** The office approves a resident's registration; it may hand out the staff pass at the same time. */
    public record ApproveRequest(
            @Size(max = 30, message = "Pass number can have at most 30 characters") String passNumber,
            @Size(max = 200, message = "Note can have at most 200 characters") String note) {
    }

    public record RejectRequest(
            @NotBlank(message = "Give a reason") @Size(max = 200, message = "Reason can have at most 200 characters")
            String reason) {
    }

    /** Matches the Flutter {@code AttendanceRecord}. */
    public record AttendanceResponse(
            UUID id,
            UUID staffId,
            String staffName,
            DomesticStaff.Category category,
            Instant checkInAt,
            Instant checkOutAt,
            Refs.GateRef gate,
            String recordedBy,
            String checkOutRecordedBy) {
    }
}
