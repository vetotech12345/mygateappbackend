package com.mygateapp.onboarding.dto;

import com.mygateapp.common.dto.Refs;
import com.mygateapp.residents.dto.ResidentDtos;
import com.mygateapp.residents.entity.FlatMembership;
import com.mygateapp.users.dto.UserDtos;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** "Add Home" in the resident app: pick a society, building and flat, then ask the society office to approve. */
public final class OnboardingDtos {

    private OnboardingDtos() {
    }

    /** A country that has at least one active society. */
    public record CountryOption(String name, long societies) {
    }

    /** A city with active societies; {@code popular} cities are shown as a grid above the A-Z list. */
    public record CityOption(String name, String state, long societies, boolean popular) {
    }

    /** Only what is needed to recognise the society: no contact details, no residents. */
    public record SocietyOption(UUID id, String name, String address, String city, String state, String pinCode) {
    }

    public record BuildingOption(UUID id, String code, String name) {
    }

    /** A flat number to pick; who lives there is never returned. */
    public record FlatOption(UUID id, String number, String wing, int floor, String label) {
    }

    @Schema(description = "Ask to join a flat. Sent as JSON, or as multipart with a JSON part 'data' and up to 3 "
            + "'documents' parts (sale deed for owners, rental agreement for tenants; JPEG, PNG, WebP or PDF).")
    public record CreateFlatRequest(
            @NotNull(message = "Select your flat") UUID flatId,
            @Schema(description = "OWNER, CO_OWNER, OWNER_FAMILY or TENANT")
            @NotNull(message = "Tell us whether you are an owner or a tenant") FlatMembership.Relation relation,
            @Schema(description = "RESIDING, MOVING_IN, LET_OUT or VACANT (the last two for owners only)")
            @NotNull(message = "Select the occupancy status") FlatMembership.OccupancyStatus occupancyStatus,
            @Schema(description = "Tenants only, optional")
            @Size(min = 2, max = 60, message = "Owner's name must be 2-60 characters")
            @Pattern(regexp = UserDtos.NAME_PATTERN, message = "Owner's name can only contain letters") String ownerName,
            @Schema(description = "Tenants only, optional", example = "9876543210") String ownerMobile) {
    }

    /**
     * One of the caller's flats: approved, waiting for approval or not approved. {@code id} is the membership id
     * (the admin panel's resident id).
     */
    public record FlatRequestResponse(
            UUID id,
            Refs.SocietyRef society,
            Refs.FlatRef flat,
            String building,
            FlatMembership.Relation relation,
            FlatMembership.Occupancy occupancy,
            FlatMembership.OccupancyStatus occupancyStatus,
            FlatMembership.Status status,
            @Schema(description = "Why the office did not approve it (REJECTED only)") String rejectionReason,
            String ownerName,
            String ownerMobile,
            boolean selfRequested,
            boolean primary,
            boolean cancellable,
            List<ResidentDtos.DocumentResponse> documents,
            Instant createdAt,
            Instant approvedAt) {
    }
}
