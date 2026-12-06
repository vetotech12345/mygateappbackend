package com.mygateapp.safety.service;

import com.mygateapp.common.Hashing;
import com.mygateapp.common.Ids;
import com.mygateapp.common.MobileNumbers;
import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.flats.service.FlatService;
import com.mygateapp.guards.entity.SocietyGate;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.safety.dto.SafetyDtos;
import com.mygateapp.safety.entity.GatePass;
import com.mygateapp.safety.entity.GatePassEvent;
import com.mygateapp.safety.repository.GatePassEventRepository;
import com.mygateapp.safety.repository.GatePassRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.GuardPermission;
import com.mygateapp.security.Permission;
import com.mygateapp.security.UserAccess;
import com.mygateapp.users.entity.User;
import com.mygateapp.vehicle.VehicleNumbers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gate passes for items leaving a flat. Residents create and cancel them; guards on duty with VISITOR_ENTRY find a pass
 * by its code and let the items out once or stop them. The office reads the log with GATE_PASS_LOG_VIEW. Contract: Flutter {@code docs/API_INTEGRATION.md} "Gate passes".
 */
@Service
public class GatePassService {

    static final Duration MAX_WINDOW = Duration.ofHours(24);
    static final Duration MAX_ADVANCE = Duration.ofDays(7);
    static final Duration EARLY_GRACE = Duration.ofMinutes(30);
    private static final int CODE_ATTEMPTS = 20;

    private final GatePassRepository passes;
    private final GatePassEventRepository events;
    private final FlatService flats;
    private final SafetySupport support;
    private final NotificationService notifications;
    private final AccessService access;
    private final Clock clock;

    public GatePassService(GatePassRepository passes, GatePassEventRepository events, FlatService flats,
                           SafetySupport support, NotificationService notifications, AccessService access, Clock clock) {
        this.passes = passes;
        this.events = events;
        this.flats = flats;
        this.support = support;
        this.notifications = notifications;
        this.access = access;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<SafetyDtos.GatePassResponse> list(SafetyDtos.PassScope scope, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        Collection<UUID> flatIds = support.visibleFlats(societyId, Permission.GATE_PASS_CREATE,
                Permission.GATE_LOG_VIEW, Permission.GATE_PASS_LOG_VIEW);
        boolean restrict = flatIds != null;
        Page<GatePass> result = scope == SafetyDtos.PassScope.PAST
                ? passes.findPast(societyId, restrict, Ids.orNil(flatIds), Pages.of(page, size))
                : passes.findCurrent(societyId, restrict, Ids.orNil(flatIds), clock.instant(), Pages.of(page, size));
        return PageResponse.of(result, p -> toResponse(p, false));
    }

    @Transactional(readOnly = true)
    public SafetyDtos.GatePassResponse get(UUID id) {
        GatePass pass = passes.findById(id).orElseThrow(() -> new ApiException(ErrorCode.GATE_PASS_NOT_FOUND));
        requireVisible(pass);
        return toResponse(pass, true);
    }

    /** Guard lookup by code: the most recent pass with the code in any status. */
    @Transactional(readOnly = true)
    public SafetyDtos.GatePassResponse verify(String code) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.VISITOR_ENTRY);
        String trimmed = code == null ? "" : code.trim();
        if (!trimmed.matches("\\d{6}")) {
            throw ApiException.field("code", "Enter the 6-digit code");
        }
        GatePass pass = passes.findFirstBySocietyIdAndCodeOrderByCreatedAtDesc(guard.societyId(), trimmed)
                .orElseThrow(() -> new ApiException(ErrorCode.GATE_PASS_NOT_FOUND));
        return toResponse(pass, true);
    }

    @Transactional
    public SafetyDtos.GatePassResponse create(SafetyDtos.CreateGatePassRequest request) {
        access.requireResidentFlat(request.flatId(), Permission.GATE_PASS_CREATE);
        Flat flat = flats.requireFlat(request.flatId());
        Instant now = clock.instant();
        validateWindow(request.validFrom(), request.validUntil(), now);
        String carrierMobile = MobileNumbers.normalizeOptional(request.carrier().mobile(), "carrierMobile");
        String vehicle = Strings.trimToNull(request.vehicleNumber()) == null ? null
                : VehicleNumbers.requireLookup(request.vehicleNumber(), "vehicleNumber");

        User creator = support.currentUser();
        GatePass pass = new GatePass();
        pass.setSocietyId(flat.getSocietyId());
        pass.setFlat(flat);
        pass.setCode(newCode(flat.getSocietyId()));
        pass.setPurpose(request.purpose());
        request.items().forEach(i -> pass.getItems().add(new GatePass.Item(i.name().trim(), i.quantity())));
        pass.setCarrierName(request.carrier().name().trim());
        pass.setCarrierMobile(carrierMobile);
        pass.setVehicleNumber(vehicle);
        pass.setValidFrom(request.validFrom());
        pass.setValidUntil(request.validUntil());
        pass.setStatus(GatePass.Status.ACTIVE);
        pass.setCreatedBy(creator);
        passes.save(pass);
        record(pass, "CREATED", "Gate pass created", itemSummary(pass), creator, null);
        return toResponse(pass, true);
    }

    @Transactional
    public SafetyDtos.GatePassResponse cancel(UUID id) {
        GatePass pass = lock(id);
        access.requireResidentFlat(pass.getFlat().getId(), Permission.GATE_PASS_CREATE);
        requireActive(pass);
        pass.setStatus(GatePass.Status.CANCELLED);
        pass.setClosedAt(clock.instant());
        record(pass, "CANCELLED", "Cancelled by the resident", null, support.currentUser(), null);
        return toResponse(pass, true);
    }

    @Transactional
    public SafetyDtos.GatePassResponse allowExit(UUID id) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.VISITOR_ENTRY);
        GatePass pass = lockForGuard(id, guard);
        requireActive(pass);
        Instant now = clock.instant();
        if (now.isBefore(pass.getValidFrom().minus(EARLY_GRACE))) {
            throw new ApiException(ErrorCode.GATE_PASS_NOT_VALID_NOW,
                    "This pass is valid from " + support.format(pass.getValidFrom(), pass.getSocietyId())
                            + ". Ask the resident to change the time.");
        }
        if (now.isAfter(pass.getValidUntil())) {
            throw new ApiException(ErrorCode.GATE_PASS_NOT_VALID_NOW,
                    "This pass expired at " + support.format(pass.getValidUntil(), pass.getSocietyId())
                            + ". Ask the resident for a new pass.");
        }
        SocietyGate gate = support.gate(guard.gateId());
        User actor = support.currentUser();
        pass.setStatus(GatePass.Status.EXITED);
        markChecked(pass, now, actor, gate);
        record(pass, "EXITED", "Items let out at " + gate.getName(), itemSummary(pass), actor, gate.getId());
        notifications.notifyUsers(support.residentsOf(pass.getFlat().getId()), pass.getSocietyId(),
                NotificationType.GATE_PASS_UPDATE, "Items left through " + gate.getName(),
                itemSummary(pass) + " checked by " + actor.displayName() + ".",
                Notification.ReferenceType.GATE_PASS, pass.getId());
        return toResponse(pass, true);
    }

    @Transactional
    public SafetyDtos.GatePassResponse reject(UUID id, SafetyDtos.ReasonRequest request) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.VISITOR_ENTRY);
        String reason = request == null ? null : Strings.trimToNull(request.reason());
        if (reason == null) {
            throw ApiException.field("reason", "Say why the items were stopped");
        }
        GatePass pass = lockForGuard(id, guard);
        requireActive(pass);
        SocietyGate gate = support.gate(guard.gateId());
        User actor = support.currentUser();
        pass.setStatus(GatePass.Status.REJECTED);
        pass.setRejectionReason(reason);
        markChecked(pass, clock.instant(), actor, gate);
        record(pass, "REJECTED", "Stopped at " + gate.getName(), reason, actor, gate.getId());
        notifications.notifyUsers(support.residentsOf(pass.getFlat().getId()), pass.getSocietyId(),
                NotificationType.GATE_PASS_UPDATE, "Items stopped at " + gate.getName(), "Reason: " + reason,
                Notification.ReferenceType.GATE_PASS, pass.getId());
        return toResponse(pass, true);
    }

    /** Job: an ACTIVE pass whose window ended unused becomes EXPIRED. */
    @Transactional
    public boolean expire(UUID id, Instant now) {
        GatePass pass = passes.findByIdForUpdate(id).orElse(null);
        if (pass == null || pass.getStatus() != GatePass.Status.ACTIVE || !pass.getValidUntil().isBefore(now)) {
            return false;
        }
        pass.setStatus(GatePass.Status.EXPIRED);
        pass.setClosedAt(now);
        record(pass, "EXPIRED", "Expired unused", null, null, null);
        return true;
    }

    // ------------------------------------------------------------------ helpers

    private void validateWindow(Instant from, Instant until, Instant now) {
        if (!until.isAfter(from)) {
            throw ApiException.field("validUntil", "The end time must be after the start time");
        }
        if (!until.isAfter(now)) {
            throw ApiException.field("validUntil", "The end time must be in the future");
        }
        if (Duration.between(from, until).compareTo(MAX_WINDOW) > 0) {
            throw ApiException.field("validUntil", "A gate pass can be valid for at most 24 hours");
        }
        if (from.isAfter(now.plus(MAX_ADVANCE))) {
            throw ApiException.field("validFrom", "A gate pass can start at most 7 days ahead");
        }
    }

    /** Random 6-digit code, unique among the society's ACTIVE passes (also enforced by a partial unique index). */
    private String newCode(UUID societyId) {
        for (int i = 0; i < CODE_ATTEMPTS; i++) {
            String code = Hashing.randomDigits(6);
            if (!passes.existsBySocietyIdAndCodeAndStatus(societyId, code, GatePass.Status.ACTIVE)) {
                return code;
            }
        }
        throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "Could not create a pass code. Please try again.");
    }

    private GatePass lock(UUID id) {
        GatePass pass = passes.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.GATE_PASS_NOT_FOUND));
        access.ensureInScope(pass.getSocietyId(), ErrorCode.GATE_PASS_NOT_FOUND);
        return pass;
    }

    private GatePass lockForGuard(UUID id, UserAccess.GuardAccess guard) {
        GatePass pass = passes.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.GATE_PASS_NOT_FOUND));
        if (!pass.getSocietyId().equals(guard.societyId())) {
            throw new ApiException(ErrorCode.GATE_PASS_NOT_FOUND);
        }
        return pass;
    }

    private void requireVisible(GatePass pass) {
        access.ensureInScope(pass.getSocietyId(), ErrorCode.GATE_PASS_NOT_FOUND);
        if (access.hasAnyPermission(pass.getSocietyId(), Permission.GATE_LOG_VIEW, Permission.GATE_PASS_LOG_VIEW)) {
            return;
        }
        if (!access.isResidentOf(pass.getFlat().getId())) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "This gate pass belongs to another flat.");
        }
        access.requireResidentFlat(pass.getFlat().getId(), Permission.GATE_PASS_CREATE);
    }

    private static void requireActive(GatePass pass) {
        switch (pass.getStatus()) {
            case ACTIVE -> {
            }
            case EXITED -> throw new ApiException(ErrorCode.GATE_PASS_NOT_ACTIVE, "These items have already been let out.");
            case REJECTED -> throw new ApiException(ErrorCode.GATE_PASS_NOT_ACTIVE, "These items were stopped at the gate.");
            case CANCELLED -> throw new ApiException(ErrorCode.GATE_PASS_NOT_ACTIVE, "The resident cancelled this pass.");
            case EXPIRED -> throw new ApiException(ErrorCode.GATE_PASS_NOT_ACTIVE, "This pass has expired.");
        }
    }

    private static void markChecked(GatePass pass, Instant at, User actor, SocietyGate gate) {
        pass.setCheckedAt(at);
        pass.setCheckedBy(actor.getId());
        pass.setCheckedByName(actor.displayName());
        pass.setGate(gate);
    }

    private static String itemSummary(GatePass pass) {
        int total = pass.getItems().stream().mapToInt(GatePass.Item::getQuantity).sum();
        return total == 1 ? "1 item" : total + " items";
    }

    private void record(GatePass pass, String type, String title, String description, User actor, UUID gateId) {
        GatePassEvent event = new GatePassEvent();
        event.setGatePassId(pass.getId());
        event.setSocietyId(pass.getSocietyId());
        event.setEventType(type);
        event.setStatus(pass.getStatus().name());
        event.setTitle(title);
        event.setDescription(description);
        event.setActorUserId(actor == null ? null : actor.getId());
        event.setActorName(actor == null ? "System" : actor.displayName());
        event.setGateId(gateId);
        event.setOccurredAt(clock.instant());
        events.save(event);
    }

    private SafetyDtos.GatePassResponse toResponse(GatePass p, boolean details) {
        return new SafetyDtos.GatePassResponse(p.getId(), p.getCode(), p.getFlat().toRef(), p.getPurpose(),
                p.getItems().stream().map(i -> new SafetyDtos.GatePassItemDto(i.getName(), i.getQuantity())).toList(),
                new SafetyDtos.PersonRef(p.getCarrierName(), p.getCarrierMobile()), p.getVehicleNumber(),
                p.getValidFrom(), p.getValidUntil(), p.getStatus(), SafetySupport.person(p.getCreatedBy()),
                p.getCreatedAt(), p.getCheckedAt(), p.getCheckedByName(), p.getGate() == null ? null : p.getGate().toRef(),
                p.getRejectionReason(),
                details ? events.findByGatePassIdOrderByOccurredAtAsc(p.getId()).stream().map(GatePassEvent::toTimeline).toList()
                        : java.util.List.of());
    }
}
