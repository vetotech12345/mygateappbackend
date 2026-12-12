package com.mygateapp.parcels.controller;

import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.parcels.dto.ParcelDtos;
import com.mygateapp.parcels.service.ParcelService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/parcels")
@Tag(name = "Parcels", description = "Parcels kept at the security desk and their handover with a collection code")
public class ParcelController {

    private final ParcelService parcelService;

    public ParcelController(ParcelService parcelService) {
        this.parcelService = parcelService;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('RESIDENT','GUARD','SOCIETY_STAFF','SUPER_ADMIN')")
    @Operation(summary = "Parcels. scope: PENDING (default, waiting at the desk, newest first) or HISTORY (collected or "
            + "returned, latest first). q searches the courier, flat number and description. Residents see their "
            + "flats' parcels with the collection code; guards and the office see the society's, without codes")
    public PageResponse<ParcelDtos.ParcelResponse> list(@RequestParam(required = false) ParcelDtos.Scope scope,
                                                        @RequestParam(required = false) String q,
                                                        @RequestParam(required = false) UUID flatId,
                                                        @RequestParam(required = false) Integer page,
                                                        @RequestParam(required = false) Integer size) {
        return parcelService.list(scope, q, flatId, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('RESIDENT','GUARD','SOCIETY_STAFF','SUPER_ADMIN')")
    @Operation(summary = "One parcel with its history")
    public ParcelDtos.ParcelResponse get(@PathVariable UUID id) {
        return parcelService.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('GUARD')")
    @Operation(summary = "A guard on duty logs a parcel left at the desk for a flat; the flat is told")
    public ParcelDtos.ParcelResponse receive(@Valid @RequestBody ParcelDtos.ReceiveRequest request) {
        return parcelService.receive(request);
    }

    @PostMapping("/{id}/handover")
    @PreAuthorize("hasRole('GUARD')")
    @Operation(summary = "The guard hands the parcel over against the flat's collection code. A wrong code is counted "
            + "(400 PARCEL_CODE_WRONG with the tries left); 5 block the code (409 PARCEL_CODE_BLOCKED)")
    public ParcelDtos.ParcelResponse handOver(@PathVariable UUID id,
                                              @Valid @RequestBody ParcelDtos.HandoverRequest request) {
        return parcelService.handOver(id, request);
    }

    @PostMapping("/{id}/return")
    @PreAuthorize("hasRole('GUARD')")
    @Operation(summary = "The guard gives the parcel back to the courier, with the reason; the flat is told")
    public ParcelDtos.ParcelResponse returnToCourier(@PathVariable UUID id,
                                                     @Valid @RequestBody ParcelDtos.ReturnRequest request) {
        return parcelService.returnToCourier(id, request);
    }

    @PostMapping("/{id}/new-code")
    @PreAuthorize("hasRole('RESIDENT')")
    @Operation(summary = "A resident of the flat replaces the collection code; the old one stops working")
    public ParcelDtos.ParcelResponse newCode(@PathVariable UUID id) {
        return parcelService.newCode(id);
    }
}
