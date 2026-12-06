package com.mygateapp.safety.controller;

import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.safety.dto.SafetyDtos;
import com.mygateapp.safety.service.EmergencyAlertService;
import com.mygateapp.safety.service.GatePassService;
import com.mygateapp.safety.service.KidPassService;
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

/** Gate passes, kid exit passes and emergency alerts (resident and guard app; the office reads and handles SOS). */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Safety", description = "Gate passes for items, kid exit passes and emergency alerts (SOS)")
public class SafetyController {

    private static final String RESIDENT = "hasRole('RESIDENT')";
    private static final String GUARD = "hasRole('GUARD')";
    private static final String RESIDENT_OR_GUARD = "hasAnyRole('RESIDENT','GUARD')";
    /** Read access for residents (own flats), guards and the office (log permissions decide in the service). */
    private static final String READERS = "hasAnyRole('RESIDENT','GUARD','SOCIETY_STAFF','SUPER_ADMIN')";
    private static final String RESPONDERS = "hasAnyRole('GUARD','SOCIETY_STAFF','SUPER_ADMIN')";

    private final GatePassService gatePasses;
    private final KidPassService kidPasses;
    private final EmergencyAlertService alerts;

    public SafetyController(GatePassService gatePasses, KidPassService kidPasses, EmergencyAlertService alerts) {
        this.gatePasses = gatePasses;
        this.kidPasses = kidPasses;
        this.alerts = alerts;
    }

    // --------------------------------------------------------------- gate passes

    @GetMapping("/gate-passes")
    @PreAuthorize(READERS)
    @Operation(summary = "CURRENT (ACTIVE, valid now first; default) or PAST. Residents: their flats. Guards and the office "
            + "(GATE_PASS_LOG_VIEW): the society")
    public PageResponse<SafetyDtos.GatePassResponse> gatePasses(@RequestParam(required = false) SafetyDtos.PassScope scope,
                                                                @RequestParam(required = false) Integer page,
                                                                @RequestParam(required = false) Integer size) {
        return gatePasses.list(scope, page, size);
    }

    @GetMapping("/gate-passes/verify")
    @PreAuthorize(GUARD)
    @Operation(summary = "Guard: the most recent pass with this 6-digit code, in any status (404 if none)")
    public SafetyDtos.GatePassResponse verifyGatePass(@RequestParam String code) {
        return gatePasses.verify(code);
    }

    @GetMapping("/gate-passes/{id}")
    @PreAuthorize(READERS)
    public SafetyDtos.GatePassResponse gatePass(@PathVariable UUID id) {
        return gatePasses.get(id);
    }

    @PostMapping("/gate-passes")
    @PreAuthorize(RESIDENT)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Resident: create a pass; the server generates a 6-digit code")
    public SafetyDtos.GatePassResponse createGatePass(@Valid @RequestBody SafetyDtos.CreateGatePassRequest request) {
        return gatePasses.create(request);
    }

    @PostMapping("/gate-passes/{id}/cancel")
    @PreAuthorize(RESIDENT)
    public SafetyDtos.GatePassResponse cancelGatePass(@PathVariable UUID id) {
        return gatePasses.cancel(id);
    }

    @PostMapping("/gate-passes/{id}/allow-exit")
    @PreAuthorize(GUARD)
    @Operation(summary = "Guard: let the items out (once), from 30 min before validFrom until validUntil")
    public SafetyDtos.GatePassResponse allowGatePassExit(@PathVariable UUID id) {
        return gatePasses.allowExit(id);
    }

    @PostMapping("/gate-passes/{id}/reject")
    @PreAuthorize(GUARD)
    @Operation(summary = "Guard: stop the items, with a reason (required)")
    public SafetyDtos.GatePassResponse rejectGatePass(@PathVariable UUID id,
                                                      @Valid @RequestBody(required = false) SafetyDtos.ReasonRequest request) {
        return gatePasses.reject(id, request);
    }

    // ---------------------------------------------------------- kid exit passes

    @GetMapping("/kid-exit-passes")
    @PreAuthorize(READERS)
    @Operation(summary = "CURRENT (ACTIVE + EXITED: overdue, out, valid now, later; default) or PAST. Residents: their "
            + "flats. Guards and the office (GATE_PASS_LOG_VIEW): the society")
    public PageResponse<SafetyDtos.KidPassResponse> kidPasses(@RequestParam(required = false) SafetyDtos.PassScope scope,
                                                              @RequestParam(required = false) Integer page,
                                                              @RequestParam(required = false) Integer size) {
        return kidPasses.list(scope, page, size);
    }

    @GetMapping("/kid-exit-passes/{id}")
    @PreAuthorize(READERS)
    public SafetyDtos.KidPassResponse kidPass(@PathVariable UUID id) {
        return kidPasses.get(id);
    }

    @PostMapping("/kid-exit-passes")
    @PreAuthorize(RESIDENT)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Parent: let a child (minor family member) of the flat leave in a window of at most 12 hours")
    public SafetyDtos.KidPassResponse createKidPass(@Valid @RequestBody SafetyDtos.CreateKidPassRequest request) {
        return kidPasses.create(request);
    }

    @PostMapping("/kid-exit-passes/{id}/cancel")
    @PreAuthorize(RESIDENT)
    public SafetyDtos.KidPassResponse cancelKidPass(@PathVariable UUID id) {
        return kidPasses.cancel(id);
    }

    @PostMapping("/kid-exit-passes/{id}/exit")
    @PreAuthorize(GUARD)
    @Operation(summary = "Guard: record that the child left (from 15 min before validFrom until validUntil)")
    public SafetyDtos.KidPassResponse kidPassExit(@PathVariable UUID id) {
        return kidPasses.markExit(id);
    }

    @PostMapping("/kid-exit-passes/{id}/return")
    @PreAuthorize(GUARD)
    @Operation(summary = "Guard: record that the child came back")
    public SafetyDtos.KidPassResponse kidPassReturn(@PathVariable UUID id) {
        return kidPasses.markReturn(id);
    }

    // --------------------------------------------------------- emergency alerts

    @GetMapping("/emergency-alerts")
    @PreAuthorize(READERS)
    @Operation(summary = "Newest first. active=true: RAISED, ACKNOWLEDGED or RESPONDING. Residents: their flats. Guards and "
            + "the office (EMERGENCY_ALERT_VIEW): the society")
    public PageResponse<SafetyDtos.EmergencyAlertResponse> alerts(@RequestParam(required = false) Boolean active,
                                                                  @RequestParam(required = false) Integer page,
                                                                  @RequestParam(required = false) Integer size) {
        return alerts.list(active, page, size);
    }

    @GetMapping("/emergency-alerts/{id}")
    @PreAuthorize(READERS)
    public SafetyDtos.EmergencyAlertResponse alert(@PathVariable UUID id) {
        return alerts.get(id);
    }

    @PostMapping("/emergency-alerts")
    @PreAuthorize(RESIDENT)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Resident: raise an SOS (send an Idempotency-Key). Alerts every guard and the flat's other residents")
    public SafetyDtos.EmergencyAlertResponse raiseAlert(@Valid @RequestBody SafetyDtos.RaiseAlertRequest request) {
        return alerts.raise(request);
    }

    @PostMapping("/emergency-alerts/{id}/acknowledge")
    @PreAuthorize(RESPONDERS)
    @Operation(summary = "Guard, or the office (EMERGENCY_ALERT_MANAGE): take the alert (only from RAISED; 409 if someone "
            + "took it)")
    public SafetyDtos.EmergencyAlertResponse acknowledgeAlert(@PathVariable UUID id) {
        return alerts.acknowledge(id);
    }

    @PostMapping("/emergency-alerts/{id}/respond")
    @PreAuthorize(GUARD)
    @Operation(summary = "Guard: on the way (acknowledges first when still RAISED)")
    public SafetyDtos.EmergencyAlertResponse respondToAlert(@PathVariable UUID id) {
        return alerts.respond(id);
    }

    @PostMapping("/emergency-alerts/{id}/resolve")
    @PreAuthorize(RESPONDERS)
    @Operation(summary = "Guard (note optional), or the office (EMERGENCY_ALERT_MANAGE, note required): close the alert")
    public SafetyDtos.EmergencyAlertResponse resolveAlert(@PathVariable UUID id,
                                                          @Valid @RequestBody(required = false) SafetyDtos.NoteRequest request) {
        return alerts.resolve(id, request);
    }

    @PostMapping("/emergency-alerts/{id}/cancel")
    @PreAuthorize(RESIDENT)
    @Operation(summary = "Resident: cancel an open alert; tells the guards to stand down")
    public SafetyDtos.EmergencyAlertResponse cancelAlert(@PathVariable UUID id,
                                                         @Valid @RequestBody(required = false) SafetyDtos.ReasonRequest request) {
        return alerts.cancel(id, request);
    }
}
