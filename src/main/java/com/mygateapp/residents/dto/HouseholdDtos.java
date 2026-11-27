package com.mygateapp.residents.dto;

import com.mygateapp.residents.entity.FamilyRelation;
import com.mygateapp.residents.entity.Pet;
import com.mygateapp.users.dto.UserDtos;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;

/** Family members and pets of a flat ({@code /flats/{flatId}/family-members}, {@code /flats/{flatId}/pets}). */
public final class HouseholdDtos {

    private HouseholdDtos() {
    }

    public record FamilyMemberRequest(
            @Schema(example = "Priya Mehta") @NotBlank(message = "Name is required")
            @Size(min = 2, max = 60, message = "Name must be 2-60 characters")
            @Pattern(regexp = UserDtos.NAME_PATTERN, message = "Name can only contain letters") String name,
            @NotNull(message = "Relation is required") FamilyRelation relation,
            @Schema(example = "9876543211") String mobile,
            @Schema(description = "Under 18") boolean minor,
            @Schema(description = "Own sign-in as a resident of the flat; needs a mobile number and an adult") boolean appAccess) {
    }

    /**
     * Matches the Flutter {@code FamilyDto}. Registered residents (owners / tenants) are listed first with
     * {@code registeredResident: true} and {@code relation: null}; their {@code id} is the resident (membership) id.
     */
    public record FamilyMemberResponse(
            UUID id,
            String name,
            FamilyRelation relation,
            String mobile,
            boolean minor,
            boolean appAccess,
            UUID userId,
            boolean registeredResident) {
    }

    public record PetRequest(
            @Schema(example = "Bruno") @NotBlank(message = "Name is required")
            @Size(max = 30, message = "Name can be at most 30 characters") String name,
            @NotNull(message = "Species is required") Pet.Species species,
            @Size(max = 40, message = "Breed can be at most 40 characters") String breed,
            @Schema(description = "Last day the vaccination is valid (yyyy-MM-dd)") LocalDate vaccinatedUntil,
            @Size(max = 200, message = "Notes can be at most 200 characters") String notes) {
    }

    /** Matches the Flutter {@code PetDto}. */
    public record PetResponse(UUID id, String name, Pet.Species species, String breed, LocalDate vaccinatedUntil,
                              String notes) {

        public static PetResponse of(Pet pet) {
            return new PetResponse(pet.getId(), pet.getName(), pet.getSpecies(), pet.getBreed(), pet.getVaccinatedUntil(),
                    pet.getNotes());
        }
    }
}
