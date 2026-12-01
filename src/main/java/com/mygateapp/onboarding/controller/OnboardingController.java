package com.mygateapp.onboarding.controller;

import com.mygateapp.onboarding.dto.OnboardingDtos;
import com.mygateapp.onboarding.service.OnboardingDirectoryService;
import com.mygateapp.residents.service.FlatRequestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * "Add Home" for the resident app. Open to every signed-in user, including someone who has just signed in with a new
 * number and belongs to no society yet. Requests are approved or rejected by the society office through
 * {@code /api/v1/residents/{id}/approve|reject}.
 */
@RestController
@RequestMapping("/api/v1/onboarding")
@Tag(name = "Onboarding", description = "Add Home: find a society, building and flat, and ask the office to approve")
public class OnboardingController {

    private final OnboardingDirectoryService directory;
    private final FlatRequestService requests;

    public OnboardingController(OnboardingDirectoryService directory, FlatRequestService requests) {
        this.directory = directory;
        this.requests = requests;
    }

    @GetMapping("/countries")
    @Operation(summary = "Countries that have active societies, most societies first")
    public List<OnboardingDtos.CountryOption> countries() {
        return directory.countries();
    }

    @GetMapping("/cities")
    @Operation(summary = "Cities with active societies, A-Z; the cities with the most societies are flagged popular")
    public List<OnboardingDtos.CityOption> cities(@RequestParam(required = false) String country,
                                                  @RequestParam(required = false) String q) {
        return directory.cities(country, q);
    }

    @GetMapping("/societies")
    @Operation(summary = "Active societies by name (at most 50): filter by city and search by name or address")
    public List<OnboardingDtos.SocietyOption> societies(@RequestParam(required = false) String country,
                                                        @RequestParam(required = false) String city,
                                                        @RequestParam(required = false) String q) {
        return directory.societies(country, city, q);
    }

    @GetMapping("/societies/{id}/buildings")
    @Operation(summary = "Active buildings (towers) of a society")
    public List<OnboardingDtos.BuildingOption> buildings(@PathVariable UUID id) {
        return directory.buildings(id);
    }

    @GetMapping("/buildings/{id}/flats")
    @Operation(summary = "Active flats of a building; search by flat number or wing")
    public List<OnboardingDtos.FlatOption> flats(@PathVariable UUID id, @RequestParam(required = false) String q) {
        return directory.flats(id, q);
    }

    @PostMapping(path = "/flat-requests", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Ask to join a flat (no documents). The society office is notified.")
    public OnboardingDtos.FlatRequestResponse request(@Valid @RequestBody OnboardingDtos.CreateFlatRequest request) {
        return requests.create(request, List.of());
    }

    @PostMapping(path = "/flat-requests", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Ask to join a flat with documents: multipart part 'data' (JSON) + up to 3 'documents' parts")
    public OnboardingDtos.FlatRequestResponse requestWithDocuments(
            @Valid @RequestPart("data") OnboardingDtos.CreateFlatRequest request,
            @RequestPart(value = "documents", required = false) List<MultipartFile> documents) {
        return requests.create(request, documents);
    }

    @GetMapping("/flat-requests")
    @Operation(summary = "My flats: approved, waiting for approval, and not approved in the last 30 days (with reason)")
    public List<OnboardingDtos.FlatRequestResponse> mine() {
        return requests.mine();
    }

    @DeleteMapping("/flat-requests/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Withdraw a request that is still waiting for approval")
    public void cancel(@PathVariable UUID id) {
        requests.cancel(id);
    }
}
