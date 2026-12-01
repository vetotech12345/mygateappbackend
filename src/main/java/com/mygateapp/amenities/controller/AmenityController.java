package com.mygateapp.amenities.controller;

import com.mygateapp.amenities.dto.AmenityDtos;
import com.mygateapp.amenities.service.AmenityBookingService;
import com.mygateapp.amenities.service.AmenityService;
import com.mygateapp.common.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Amenities and amenity bookings: residents in the Flutter app, the society office in the admin panel. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Amenities", description = "Bookable facilities, their slots and bookings")
public class AmenityController {

    private static final String RESIDENT = "hasRole('RESIDENT')";
    private static final String ADMIN = "hasAnyRole('SOCIETY_ADMIN','SUPER_ADMIN')";
    private static final String RESIDENT_OR_ADMIN = "hasAnyRole('RESIDENT','SOCIETY_ADMIN','SUPER_ADMIN')";

    private final AmenityService amenities;
    private final AmenityBookingService bookings;

    public AmenityController(AmenityService amenities, AmenityBookingService bookings) {
        this.amenities = amenities;
        this.bookings = bookings;
    }

    // ----------------------------------------------------------------- amenities

    @GetMapping("/amenities")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    @Operation(summary = "Amenities of the society, open ones first. Closed ones (active=false) are listed but cannot be booked")
    public List<AmenityDtos.AmenityResponse> amenities() {
        return amenities.list();
    }

    @GetMapping("/amenities/{id}")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    public AmenityDtos.AmenityResponse amenity(@PathVariable UUID id) {
        return amenities.get(id);
    }

    @GetMapping("/amenities/{id}/slots")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    @Operation(summary = "Slots of one calendar day (society time zone), in order. bookedByMe: one of the caller's flats holds it")
    public List<AmenityDtos.SlotResponse> slots(@PathVariable UUID id,
                                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return amenities.slots(id, date);
    }

    @PostMapping("/amenities")
    @PreAuthorize(ADMIN)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Society office: add an amenity with its opening hours, slot length, fee and rules")
    public AmenityDtos.AmenityResponse createAmenity(@Valid @RequestBody AmenityDtos.AmenityRequest request) {
        return amenities.create(request);
    }

    @PutMapping("/amenities/{id}")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: change an amenity (or close it with active=false). Existing bookings are kept")
    public AmenityDtos.AmenityResponse updateAmenity(@PathVariable UUID id,
                                                     @Valid @RequestBody AmenityDtos.AmenityRequest request) {
        return amenities.update(id, request);
    }

    // ------------------------------------------------------------------ bookings

    @GetMapping("/amenity-bookings")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    @Operation(summary = "Bookings of the caller's flats (the society office sees all). UPCOMING (default): pending or "
            + "confirmed and not over, soonest first. PAST: everything else, newest first")
    public PageResponse<AmenityDtos.BookingResponse> bookings(@RequestParam(required = false) AmenityDtos.BookingScope scope,
                                                              @RequestParam(required = false) Integer page,
                                                              @RequestParam(required = false) Integer size) {
        return bookings.list(scope, page, size);
    }

    @GetMapping("/amenity-bookings/{id}")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    public AmenityDtos.BookingResponse booking(@PathVariable UUID id) {
        return bookings.get(id);
    }

    @PostMapping("/amenity-bookings")
    @PreAuthorize(RESIDENT)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Book a listed slot for the caller's flat: PENDING when the amenity needs approval, else CONFIRMED. "
            + "409 AMENITY_CLOSED / AMENITY_SLOT_TAKEN / AMENITY_BOOKING_LIMIT")
    public AmenityDtos.BookingResponse book(@Valid @RequestBody AmenityDtos.CreateBookingRequest request) {
        return bookings.create(request);
    }

    @PostMapping("/amenity-bookings/{id}/cancel")
    @PreAuthorize(RESIDENT)
    @Operation(summary = "Cancel a pending or confirmed booking up to cancelCutoffMinutes before it starts")
    public AmenityDtos.BookingResponse cancel(@PathVariable UUID id) {
        return bookings.cancel(id);
    }

    @PostMapping("/amenity-bookings/{id}/approve")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: confirm a pending booking. Tells the flat (AMENITY_BOOKING)")
    public AmenityDtos.BookingResponse approve(@PathVariable UUID id) {
        return bookings.approve(id);
    }

    @PostMapping("/amenity-bookings/{id}/reject")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: reject a pending booking with a reason. Tells the flat (AMENITY_BOOKING)")
    public AmenityDtos.BookingResponse reject(@PathVariable UUID id, @Valid @RequestBody AmenityDtos.RejectRequest request) {
        return bookings.reject(id, request);
    }
}
