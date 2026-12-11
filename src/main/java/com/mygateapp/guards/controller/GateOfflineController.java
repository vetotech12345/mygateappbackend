package com.mygateapp.guards.controller;

import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.guards.dto.GateSyncDtos;
import com.mygateapp.guards.entity.GateOfflineAction;
import com.mygateapp.guards.service.GateOfflineSyncService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Guards & gates", description = "Security guards, gate assignments, shifts and gates")
public class GateOfflineController {

    private final GateOfflineSyncService service;

    public GateOfflineController(GateOfflineSyncService service) {
        this.service = service;
    }

    @PostMapping("/gate/offline-actions")
    @PreAuthorize("hasRole('GUARD')")
    @Operation(summary = "Guard offline mode: send exits recorded while the gate phone had no network",
            description = "At most 100 per call, applied in order at the time they happened (at most 24 hours ago). "
                    + "Each is checked like a live exit (guard permission, society, still inside). Being on duty now is "
                    + "not required. Sending the same clientActionId again returns the stored result (duplicate=true). "
                    + "Only exits: entries always need the network.")
    public GateSyncDtos.SyncResponse sync(@Valid @RequestBody GateSyncDtos.SyncRequest request) {
        return service.sync(request);
    }

    @GetMapping("/gate/offline-actions")
    @PreAuthorize("hasAnyRole('GUARD','SOCIETY_STAFF','SUPER_ADMIN')")
    @Operation(summary = "Exits recorded offline at the society's gates, newest first (needs VISITOR_LOG_VIEW or GATE_LOG_VIEW)")
    public PageResponse<GateSyncDtos.OfflineActionResponse> list(
            @RequestParam(required = false) GateOfflineAction.Outcome outcome,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return service.list(outcome, page, size);
    }
}
