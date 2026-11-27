package com.mygateapp.residents.controller;

import com.mygateapp.residents.dto.HouseholdDtos;
import com.mygateapp.residents.service.HouseholdService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/flats/{flatId}")
@PreAuthorize("hasRole('RESIDENT')")
@Tag(name = "Household", description = "Family members and pets of a flat (resident app)")
public class HouseholdController {

    private final HouseholdService household;

    public HouseholdController(HouseholdService household) {
        this.household = household;
    }

    @GetMapping("/family-members")
    @Operation(summary = "Everyone living in the flat: registered residents first (read-only), then family members")
    public List<HouseholdDtos.FamilyMemberResponse> family(@PathVariable UUID flatId) {
        return household.familyOf(flatId);
    }

    @PostMapping("/family-members")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add a family member. appAccess creates a resident sign-in for their mobile number")
    public HouseholdDtos.FamilyMemberResponse addFamilyMember(@PathVariable UUID flatId,
                                                              @Valid @RequestBody HouseholdDtos.FamilyMemberRequest request) {
        return household.addFamilyMember(flatId, request);
    }

    @PutMapping("/family-members/{memberId}")
    public HouseholdDtos.FamilyMemberResponse updateFamilyMember(@PathVariable UUID flatId, @PathVariable UUID memberId,
                                                                 @Valid @RequestBody HouseholdDtos.FamilyMemberRequest request) {
        return household.updateFamilyMember(flatId, memberId, request);
    }

    @DeleteMapping("/family-members/{memberId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove a family member; also removes their app access")
    public void removeFamilyMember(@PathVariable UUID flatId, @PathVariable UUID memberId) {
        household.removeFamilyMember(flatId, memberId);
    }

    @GetMapping("/pets")
    public List<HouseholdDtos.PetResponse> pets(@PathVariable UUID flatId) {
        return household.petsOf(flatId);
    }

    @PostMapping("/pets")
    @ResponseStatus(HttpStatus.CREATED)
    public HouseholdDtos.PetResponse addPet(@PathVariable UUID flatId, @Valid @RequestBody HouseholdDtos.PetRequest request) {
        return household.addPet(flatId, request);
    }

    @PutMapping("/pets/{petId}")
    public HouseholdDtos.PetResponse updatePet(@PathVariable UUID flatId, @PathVariable UUID petId,
                                               @Valid @RequestBody HouseholdDtos.PetRequest request) {
        return household.updatePet(flatId, petId, request);
    }

    @DeleteMapping("/pets/{petId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removePet(@PathVariable UUID flatId, @PathVariable UUID petId) {
        household.removePet(flatId, petId);
    }
}
