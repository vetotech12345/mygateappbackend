package com.mygateapp.safety.service;

import com.mygateapp.common.Ids;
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
import com.mygateapp.residents.entity.FamilyMember;
import com.mygateapp.residents.repository.FamilyMemberRepository;
import com.mygateapp.safety.dto.SafetyDtos;
import com.mygateapp.safety.entity.KidExitPass;
import com.mygateapp.safety.entity.KidPassEvent;
import com.mygateapp.safety.repository.KidExitPassRepository;
import com.mygateapp.safety.repository.KidPassEventRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.GuardPermission;
import com.mygateapp.security.Permission;
import com.mygateapp.security.UserAccess;
import com.mygateapp.users.entity.User;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Kid exit passes: a parent lets a child of the flat (a minor family member) leave in a time window; a guard on duty
 * with VISITOR_ENTRY records the exit and the return, and both notify the flat. The office reads the log with
 * GATE_PASS_LOG_VIEW. Contract: Flutter
 * {@code docs/API_INTEGRATION.md} "Kid exit passes".
 */
@Service
public class KidPassService {

    static final Duration MAX_WINDOW = Duration.ofHours(12);
    static final Duration MAX_ADVANCE = Duration.ofDays(7);
    static final Duration EARLY_GRACE = Duration.ofMinutes(15);

    private final KidExitPassRepository passes;
    private final KidPassEventRepository events;
    private final FamilyMemberRepository familyMembers;
    private final FlatService flats;
    private final SafetySupport support;
    private final NotificationService notifications;
    private final AccessService access;
    private final Clock clock;

    public KidPassService(KidExitPassRepository passes, KidPassEventRepository events,
                          FamilyMemberRepository familyMembers, FlatService flats, SafetySupport support,
                          NotificationService notifications, AccessService access, Clock clock) {
        this.passes = passes;
        this.events = events;
        this.familyMembers = familyMembers;
        this.flats = flats;
        this.support = support;
        this.notifications = notifications;
        this.access = access;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<SafetyDtos.KidPassResponse> list(SafetyDtos.PassScope scope, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        Collection<UUID> flatIds = support.visibleFlats(societyId, Permission.KID_PASS_CREATE,
                Permission.GATE_LOG_VIEW, Permission.GATE_PASS_LOG_VIEW);
        boolean restrict = flatIds != null;
        Page<KidExitPass> result = scope == SafetyDtos.PassScope.PAST
                ? passes.findPast(societyId, restrict, Ids.orNil(flatIds), Pages.of(page, size))
                : passes.findCurrent(societyId, restrict, Ids.orNil(flatIds), clock.instant(), Pages.of(page, size));
        return PageResponse.of(result, p -> toResponse(p, false));
    }

    @Transactional(readOnly = true)
    public SafetyDtos.KidPassResponse get(UUID id) {
        KidExitPass pass = passes.findById(id).orElseThrow(() -> new ApiException(ErrorCode.KID_PASS_NOT_FOUND));
        requireVisible(pass);
        return toResponse(pass, true);
    }

    @Transactional
    public SafetyDtos.KidPassResponse create(SafetyDtos.CreateKidPassRequest request) {
        access.requireResidentFlat(request.flatId(), Permission.KID_PASS_CREATE);
        Flat flat = flats.requireFlat(request.flatId());
        FamilyMember child = familyMembers.findVisibleForFlat(flat.getId()).stream()
                .filter(f -> f.getId().equals(request.childMemberId()) && f.isMinor())
                .findFirst()
                .orElseThrow(() -> ApiException.field("childMemberId",
                        "Choose a child of this flat. Mark them as under 18 in My Family first."));
        Instant now = clock.instant();
        Instant from = request.validFrom();
        Instant until = request.validUntil();
        if (!until.isAfter(from)) {
            throw ApiException.field("validUntil", "The return time must be after the start time");
        }
        if (!until.isAfter(now)) {
            throw ApiException.field("validUntil", "The return time must be in the future");
        }
        if (Duration.between(from, until).compareTo(MAX_WINDOW) > 0) {
            throw ApiException.field("validUntil", "A kid exit pass can be valid for at most 12 hours");
        }
        if (from.isAfter(now.plus(MAX_ADVANCE))) {
            throw ApiException.field("validFrom", "A kid exit pass can start at most 7 days ahead");
        }
        if (passes.existsOverlapping(child.getId(), from, until)) {
            throw new ApiException(ErrorCode.KID_PASS_OVERLAP);
        }
        User creator = support.currentUser();
        KidExitPass pass = new KidExitPass();
        pass.setSocietyId(flat.getSocietyId());
        pass.setFlat(flat);
        pass.setChildMemberId(child.getId());
        pass.setChildName(child.getName());
        pass.setValidFrom(from);
        pass.setValidUntil(until);
        pass.setStatus(KidExitPass.Status.ACTIVE);
        pass.setCompanion(Strings.trimToNull(request.companion()));
        pass.setNote(Strings.trimToNull(request.note()));
        pass.setCreatedBy(creator);
        passes.save(pass);
        record(pass, "CREATED", "Pass created", pass.getNote(), creator, null);
        return toResponse(pass, true);
    }

    @Transactional
    public SafetyDtos.KidPassResponse cancel(UUID id) {
        KidExitPass pass = lock(id);
        access.requireResidentFlat(pass.getFlat().getId(), Permission.KID_PASS_CREATE);
        if (pass.getStatus() == KidExitPass.Status.EXITED) {
            throw new ApiException(ErrorCode.KID_PASS_NOT_ACTIVE, pass.getChildName() + " has already left on this pass.");
        }
        requireActive(pass);
        pass.setStatus(KidExitPass.Status.CANCELLED);
        pass.setClosedAt(clock.instant());
        record(pass, "CANCELLED", "Cancelled by the parent", null, support.currentUser(), null);
        return toResponse(pass, true);
    }

    @Transactional
    public SafetyDtos.KidPassResponse markExit(UUID id) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.VISITOR_ENTRY);
        KidExitPass pass = lockForGuard(id, guard);
        if (pass.getStatus() == KidExitPass.Status.EXITED) {
            throw new ApiException(ErrorCode.KID_PASS_NOT_ACTIVE, pass.getChildName() + " has already left on this pass.");
        }
        requireActive(pass);
        Instant now = clock.instant();
        if (now.isBefore(pass.getValidFrom().minus(EARLY_GRACE))) {
            throw new ApiException(ErrorCode.KID_PASS_NOT_VALID_NOW, pass.getChildName() + " may leave from "
                    + support.format(pass.getValidFrom(), pass.getSocietyId()) + ". Call the parent if needed.");
        }
        if (now.isAfter(pass.getValidUntil())) {
            throw new ApiException(ErrorCode.KID_PASS_NOT_VALID_NOW, "This pass ended at "
                    + support.format(pass.getValidUntil(), pass.getSocietyId()) + ". Call the parent before letting "
                    + pass.getChildName() + " out.");
        }
        SocietyGate gate = support.gate(guard.gateId());
        User actor = support.currentUser();
        pass.setStatus(KidExitPass.Status.EXITED);
        pass.setExitAt(now);
        pass.setExitGate(gate);
        pass.setExitRecordedBy(actor.getId());
        pass.setExitRecordedByName(actor.displayName());
        record(pass, "EXITED", "Left through " + gate.getName(), pass.getCompanion() == null ? "Alone" : "With " + pass.getCompanion(),
                actor, gate.getId());
        String with = pass.getCompanion() == null ? "alone" : "with " + pass.getCompanion();
        notifications.notifyUsers(support.residentsOf(pass.getFlat().getId()), pass.getSocietyId(),
                NotificationType.KID_EXIT_UPDATE, pass.getChildName() + " left through " + gate.getName(),
                "Left " + with + " at " + support.format(now, pass.getSocietyId()) + ". Expected back by "
                        + support.format(pass.getValidUntil(), pass.getSocietyId()) + ".",
                Notification.ReferenceType.KID_EXIT_PASS, pass.getId());
        return toResponse(pass, true);
    }

    @Transactional
    public SafetyDtos.KidPassResponse markReturn(UUID id) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.VISITOR_ENTRY);
        KidExitPass pass = lockForGuard(id, guard);
        if (pass.getStatus() != KidExitPass.Status.EXITED) {
            throw new ApiException(ErrorCode.KID_PASS_NOT_OUT);
        }
        Instant now = clock.instant();
        SocietyGate gate = support.gate(guard.gateId());
        User actor = support.currentUser();
        pass.setStatus(KidExitPass.Status.RETURNED);
        pass.setReturnAt(now.isBefore(pass.getExitAt()) ? pass.getExitAt() : now);
        pass.setReturnGate(gate);
        pass.setReturnRecordedBy(actor.getId());
        pass.setReturnRecordedByName(actor.displayName());
        record(pass, "RETURNED", "Came back through " + gate.getName(), null, actor, gate.getId());
        notifications.notifyUsers(support.residentsOf(pass.getFlat().getId()), pass.getSocietyId(),
                NotificationType.KID_EXIT_UPDATE, pass.getChildName() + " is back",
                "Came in through " + gate.getName() + " at " + support.format(pass.getReturnAt(), pass.getSocietyId()) + ".",
                Notification.ReferenceType.KID_EXIT_PASS, pass.getId());
        return toResponse(pass, true);
    }

    /** Job: an ACTIVE pass whose window ended unused becomes EXPIRED (an EXITED child stays "out" until recorded). */
    @Transactional
    public boolean expire(UUID id, Instant now) {
        KidExitPass pass = passes.findByIdForUpdate(id).orElse(null);
        if (pass == null || pass.getStatus() != KidExitPass.Status.ACTIVE || !pass.getValidUntil().isBefore(now)) {
            return false;
        }
        pass.setStatus(KidExitPass.Status.EXPIRED);
        pass.setClosedAt(now);
        record(pass, "EXPIRED", "Expired unused", null, null, null);
        return true;
    }

    // ------------------------------------------------------------------ helpers

    private KidExitPass lock(UUID id) {
        KidExitPass pass = passes.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.KID_PASS_NOT_FOUND));
        access.ensureInScope(pass.getSocietyId(), ErrorCode.KID_PASS_NOT_FOUND);
        return pass;
    }

    private KidExitPass lockForGuard(UUID id, UserAccess.GuardAccess guard) {
        KidExitPass pass = passes.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.KID_PASS_NOT_FOUND));
        if (!pass.getSocietyId().equals(guard.societyId())) {
            throw new ApiException(ErrorCode.KID_PASS_NOT_FOUND);
        }
        return pass;
    }

    private void requireVisible(KidExitPass pass) {
        access.ensureInScope(pass.getSocietyId(), ErrorCode.KID_PASS_NOT_FOUND);
        if (access.hasAnyPermission(pass.getSocietyId(), Permission.GATE_LOG_VIEW, Permission.GATE_PASS_LOG_VIEW)) {
            return;
        }
        if (!access.isResidentOf(pass.getFlat().getId())) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "This pass belongs to another flat.");
        }
        access.requireResidentFlat(pass.getFlat().getId(), Permission.KID_PASS_CREATE);
    }

    private static void requireActive(KidExitPass pass) {
        switch (pass.getStatus()) {
            case ACTIVE -> {
            }
            case EXITED -> throw new ApiException(ErrorCode.KID_PASS_NOT_ACTIVE, "The child is already out on this pass.");
            case RETURNED -> throw new ApiException(ErrorCode.KID_PASS_NOT_ACTIVE, "This pass has already been used.");
            case CANCELLED -> throw new ApiException(ErrorCode.KID_PASS_NOT_ACTIVE, "The parent cancelled this pass.");
            case EXPIRED -> throw new ApiException(ErrorCode.KID_PASS_NOT_ACTIVE, "This pass has expired.");
        }
    }

    private void record(KidExitPass pass, String type, String title, String description, User actor, UUID gateId) {
        KidPassEvent event = new KidPassEvent();
        event.setKidPassId(pass.getId());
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

    private SafetyDtos.KidPassResponse toResponse(KidExitPass p, boolean details) {
        return new SafetyDtos.KidPassResponse(p.getId(), p.getFlat().toRef(),
                new SafetyDtos.ChildRef(p.getChildMemberId(), p.getChildName()), p.getValidFrom(), p.getValidUntil(),
                p.getStatus(), SafetySupport.person(p.getCreatedBy()), p.getCreatedAt(), p.getCompanion(), p.getNote(),
                p.getExitAt(), p.getExitGate() == null ? null : p.getExitGate().toRef(), p.getExitRecordedByName(),
                p.getReturnAt(), p.getReturnRecordedByName(),
                details ? events.findByKidPassIdOrderByOccurredAtAsc(p.getId()).stream().map(KidPassEvent::toTimeline).toList()
                        : List.of());
    }
}
