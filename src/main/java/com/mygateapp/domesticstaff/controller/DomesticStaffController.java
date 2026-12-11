package com.mygateapp.domesticstaff.controller;

import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.StatusRequest;
import com.mygateapp.domesticstaff.dto.StaffDtos;
import com.mygateapp.domesticstaff.entity.DomesticStaff;
import com.mygateapp.domesticstaff.service.DomesticStaffService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/domestic-staff")
@Tag(name = "Domestic staff", description = "Maids, drivers, cooks...: registration, flat assignment and gate attendance")
public class DomesticStaffController {

    private static final String ADMINS = "hasAnyRole('SOCIETY_STAFF','SUPER_ADMIN')";
    private static final String MEMBERS = "hasAnyRole('RESIDENT','GUARD','SOCIETY_STAFF','SUPER_ADMIN')";
    private static final String RESIDENTS = "hasRole('RESIDENT')";

    private final DomesticStaffService service;

    public DomesticStaffController(DomesticStaffService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize(MEMBERS)
    @Operation(summary = "Staff list: residents get active staff assigned to their flats; guards active staff of the "
            + "society; the office everyone (approval=PENDING: registrations waiting for approval)")
    public PageResponse<StaffDtos.StaffResponse> list(@RequestParam(required = false) String q,
                                                      @RequestParam(required = false) DomesticStaff.Presence presence,
                                                      @RequestParam(required = false) DomesticStaff.Category category,
                                                      @RequestParam(required = false) DomesticStaff.Approval approval,
                                                      @RequestParam(required = false) Integer page,
                                                      @RequestParam(required = false) Integer size) {
        return service.list(q, presence, category, approval, page, size);
    }

    @GetMapping("/mine")
    @PreAuthorize(RESIDENTS)
    @Operation(summary = "The resident's domestic help: everyone linked to their flats, with the registration status "
            + "(pending, approved, rejected)")
    public PageResponse<StaffDtos.StaffResponse> mine(@RequestParam(required = false) Integer page,
                                                      @RequestParam(required = false) Integer size) {
        return service.mine(page, size);
    }

    @PostMapping("/registrations")
    @PreAuthorize(RESIDENTS)
    @Operation(summary = "Add domestic help to the resident's flat (STAFF_REGISTER_OWN)",
            description = "Someone new to the society waits for the society office (outcome SUBMITTED; INACTIVE until "
                    + "approved). Someone the society already approved is linked at once (LINKED); someone another "
                    + "flat registered and the office has not decided on yet is linked too (LINKED_PENDING). One person "
                    + "is stored once per society, by mobile number. Upload the photo next with POST /{id}/photo.")
    public StaffDtos.RegistrationResult register(@Valid @RequestBody StaffDtos.RegistrationRequest request) {
        return service.register(request);
    }

    @PutMapping("/registrations/{id}")
    @PreAuthorize(RESIDENTS)
    @Operation(summary = "Correct a registration waiting for approval, or resubmit a rejected one (residents of the "
            + "flat it was registered for)")
    public StaffDtos.StaffResponse updateRegistration(@PathVariable UUID id,
                                                      @Valid @RequestBody StaffDtos.RegistrationUpdate request) {
        return service.updateRegistration(id, request);
    }

    @DeleteMapping("/{id}/flats/{flatId}")
    @PreAuthorize(RESIDENTS)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove domestic help from the resident's flat; a registration not approved yet is withdrawn "
            + "when no flat is left")
    public void removeFromFlat(@PathVariable UUID id, @PathVariable UUID flatId) {
        service.removeFromFlat(id, flatId);
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize(ADMINS)
    @Operation(summary = "Approve domestic help a resident registered (STAFF_APPROVE); optionally hand out the pass",
            description = "Activating the registration with PATCH /{id}/status does the same.")
    public StaffDtos.StaffResponse approve(@PathVariable UUID id,
                                           @Valid @RequestBody(required = false) StaffDtos.ApproveRequest request) {
        return service.approve(id, request);
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize(ADMINS)
    @Operation(summary = "Reject domestic help a resident registered (STAFF_APPROVE); the residents get the reason")
    public StaffDtos.StaffResponse reject(@PathVariable UUID id, @Valid @RequestBody StaffDtos.RejectRequest request) {
        return service.reject(id, request);
    }

    @GetMapping("/attendance")
    @PreAuthorize(MEMBERS)
    @Operation(summary = "Attendance history (Flutter path), optionally for one staff member")
    public PageResponse<StaffDtos.AttendanceResponse> attendance(
            @RequestParam(required = false) UUID staffId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return service.attendanceHistory(staffId, from, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize(MEMBERS)
    public StaffDtos.StaffResponse get(@PathVariable UUID id) {
        return service.get(id);
    }

    @GetMapping("/{id}/attendance")
    @PreAuthorize(MEMBERS)
    public PageResponse<StaffDtos.AttendanceResponse> attendanceOf(
            @PathVariable UUID id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return service.attendanceHistory(id, from, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(ADMINS)
    public StaffDtos.StaffResponse create(@Valid @RequestBody StaffDtos.StaffRequest request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    @PreAuthorize(ADMINS)
    @Operation(summary = "Update a staff member; flatIds replaces the flat assignments when provided")
    public StaffDtos.StaffResponse update(@PathVariable UUID id, @Valid @RequestBody StaffDtos.StaffRequest request) {
        return service.update(id, request);
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize(ADMINS)
    public StaffDtos.StaffResponse updateStatus(@PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        return service.updateStatus(id, request);
    }

    @PostMapping(path = "/{id}/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('RESIDENT','SOCIETY_STAFF','SUPER_ADMIN')")
    @Operation(summary = "Upload the staff photo (multipart part 'photo', JPEG/PNG/WebP, max 5 MB)",
            description = "The office; residents only for a registration of their flat that is not approved yet.")
    public StaffDtos.StaffResponse uploadPhoto(@PathVariable UUID id, @RequestPart("photo") MultipartFile photo) {
        return service.uploadPhoto(id, photo);
    }

    @PostMapping("/{id}/check-in")
    @PreAuthorize("hasRole('GUARD')")
    @Operation(summary = "Record arrival (guard on duty with STAFF_ATTENDANCE). Notifies residents of the assigned flats.")
    public StaffDtos.StaffResponse checkIn(@PathVariable UUID id) {
        return service.checkIn(id);
    }

    @PostMapping("/{id}/check-out")
    @PreAuthorize("hasRole('GUARD')")
    public StaffDtos.StaffResponse checkOut(@PathVariable UUID id) {
        return service.checkOut(id);
    }
}
