package com.mygateapp.safety.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.common.Ids;
import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.flats.service.FlatService;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.residents.entity.FamilyMember;
import com.mygateapp.residents.entity.FlatMembership;
import com.mygateapp.residents.repository.FamilyMemberRepository;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.safety.dto.SafetyDtos;
import com.mygateapp.safety.entity.EmergencyAlert;
import com.mygateapp.safety.entity.EmergencyAlertEvent;
import com.mygateapp.safety.repository.EmergencyAlertEventRepository;
import com.mygateapp.safety.repository.EmergencyAlertRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.users.entity.User;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Emergency alerts (SOS). A resident raises one for their flat; every guard of the society (all gates, on or off
 * duty) and the flat's other residents are told at once. Guards acknowledge, respond and resolve; the resident can
 * cancel while it is open. The society office sees every alert with EMERGENCY_ALERT_VIEW and can acknowledge and
 * resolve one with EMERGENCY_ALERT_MANAGE (resolving from the office needs a note). Both notification types are
 * mandatory. Retries are de-duplicated by the
 * {@code Idempotency-Key} filter. Contract: Flutter {@code docs/API_INTEGRATION.md} "Emergency alerts (SOS)".
 */
@Service
public class EmergencyAlertService {

    private final EmergencyAlertRepository alerts;
    private final EmergencyAlertEventRepository events;
    private final FlatMembershipRepository flatMemberships;
    private final FamilyMemberRepository familyMembers;
    private final FlatService flats;
    private final SafetySupport support;
    private final NotificationService notifications;
    private final AccessService access;
    private final AuditService audit;
    private final Clock clock;

    public EmergencyAlertService(EmergencyAlertRepository alerts, EmergencyAlertEventRepository events,
                                 FlatMembershipRepository flatMemberships, FamilyMemberRepository familyMembers,
                                 FlatService flats, SafetySupport support, NotificationService notifications,
                                 AccessService access, AuditService audit, Clock clock) {
        this.alerts = alerts;
        this.events = events;
        this.flatMemberships = flatMemberships;
        this.familyMembers = familyMembers;
        this.flats = flats;
        this.support = support;
        this.notifications = notifications;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    /** {@code active}: true = open alerts, false = closed, null = all. Newest first. */
    @Transactional(readOnly = true)
    public PageResponse<SafetyDtos.EmergencyAlertResponse> list(Boolean active, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        Collection<UUID> flatIds = support.visibleFlats(societyId, Permission.EMERGENCY_RAISE,
                Permission.EMERGENCY_RESPOND, Permission.EMERGENCY_ALERT_VIEW);
        Set<EmergencyAlert.Status> statuses = active == null ? EnumSet.allOf(EmergencyAlert.Status.class)
                : active ? EmergencyAlert.OPEN : EmergencyAlert.CLOSED;
        return PageResponse.of(alerts.search(societyId, statuses, flatIds != null, Ids.orNil(flatIds), Pages.of(page, size)),
                a -> toResponse(a, false));
    }

    @Transactional(readOnly = true)
    public SafetyDtos.EmergencyAlertResponse get(UUID id) {
        EmergencyAlert alert = alerts.findById(id).orElseThrow(() -> new ApiException(ErrorCode.ALERT_NOT_FOUND));
        requireVisible(alert);
        return toResponse(alert, true);
    }

    @Transactional
    public SafetyDtos.EmergencyAlertResponse raise(SafetyDtos.RaiseAlertRequest request) {
        access.requireResidentFlat(request.flatId(), Permission.EMERGENCY_RAISE);
        Flat flat = flats.requireFlat(request.flatId());
        if (alerts.existsByFlatIdAndStatusIn(flat.getId(), EmergencyAlert.OPEN)) {
            throw new ApiException(ErrorCode.ALERT_ALREADY_OPEN);
        }
        User raiser = support.currentUser();
        Instant now = clock.instant();
        EmergencyAlert alert = new EmergencyAlert();
        alert.setSocietyId(flat.getSocietyId());
        alert.setFlat(flat);
        alert.setCategory(request.category());
        alert.setStatus(EmergencyAlert.Status.RAISED);
        alert.setNote(Strings.trimToNull(request.note()));
        alert.setRaisedBy(raiser);
        alert.setRaisedAt(now);
        alert.getNotifiedFamily().addAll(householdToTell(flat.getId(), raiser.getId()));
        try {
            // Flushed now so a concurrent second SOS for the flat hits the partial unique index here, not at commit.
            alerts.saveAndFlush(alert);
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(ErrorCode.ALERT_ALREADY_OPEN);
        }
        record(alert, "RAISED", "SOS raised: " + alert.getCategory().label(), alert.getNote(), raiser);

        String flatLabel = flat.toRef().label();
        String what = alert.getCategory().label() + " at " + flatLabel;
        notifications.notifyUsers(support.allGuards(alert.getSocietyId()), alert.getSocietyId(), NotificationType.EMERGENCY_ALERT,
                "SOS: " + what, alert.getNote() != null ? raiser.displayName() + ": " + alert.getNote()
                        : raiser.displayName() + " needs help. Tap to respond.",
                Notification.ReferenceType.EMERGENCY_ALERT, alert.getId());
        notifications.notifyUsers(support.residentsOfExcept(flat.getId(), raiser.getId()), alert.getSocietyId(),
                NotificationType.EMERGENCY_ALERT, raiser.displayName() + " raised an SOS",
                alert.getCategory().label() + ". Security has been alerted.",
                Notification.ReferenceType.EMERGENCY_ALERT, alert.getId());
        // The office (EMERGENCY_ALERT_VIEW), once: people already told as a guard or as a resident of the flat are skipped.
        Set<UUID> told = new HashSet<>(support.allGuards(alert.getSocietyId()));
        told.addAll(support.residentsOf(flat.getId()));
        List<UUID> office = access.userIdsWithPermission(alert.getSocietyId(), Permission.EMERGENCY_ALERT_VIEW).stream()
                .filter(id -> !told.contains(id)).toList();
        notifications.notifyUsers(office, alert.getSocietyId(), NotificationType.EMERGENCY_ALERT, "SOS: " + what,
                raiser.displayName() + " needs help. Open the SOS monitor.", Notification.ReferenceType.EMERGENCY_ALERT,
                alert.getId());
        return toResponse(alert, true);
    }

    /** A guard takes the alert, or the office acknowledges it (EMERGENCY_ALERT_MANAGE). Only from RAISED. */
    @Transactional
    public SafetyDtos.EmergencyAlertResponse acknowledge(UUID id) {
        EmergencyAlert alert = lockForResponder(id);
        switch (alert.getStatus()) {
            case RAISED -> {
            }
            case ACKNOWLEDGED, RESPONDING -> throw new ApiException(ErrorCode.ALERT_ALREADY_TAKEN,
                    "Already taken by " + alert.getAcknowledgedBy().displayName() + ".");
            case RESOLVED, CANCELLED -> throw new ApiException(ErrorCode.ALERT_CLOSED);
        }
        User actor = support.currentUser();
        if (!actsAsGuard(alert.getSocietyId())) {
            alert.setStatus(EmergencyAlert.Status.ACKNOWLEDGED);
            alert.setAcknowledgedBy(actor);
            alert.setAcknowledgedAt(clock.instant());
            record(alert, "ACKNOWLEDGED", "Acknowledged by the society office", null, actor);
            notifyFlat(alert, "The society office has seen your SOS", actor.displayName() + " is handling it.", actor.getId());
            audit.record(alert.getSocietyId(), "EMERGENCY_ALERT_ACKNOWLEDGED", "EMERGENCY_ALERT", alert.getId(),
                    "Acknowledged SOS from " + alert.getFlat().toRef().label(), Map.of("category", alert.getCategory().name()));
            return toResponse(alert, true);
        }
        markAcknowledged(alert, actor);
        notifyFlat(alert, "Security has seen your SOS", actor.displayName() + " is handling it.", actor.getId());
        return toResponse(alert, true);
    }

    /** "On the way". From RAISED it acknowledges first. */
    @Transactional
    public SafetyDtos.EmergencyAlertResponse respond(UUID id) {
        EmergencyAlert alert = lockForGuard(id);
        User guard = support.currentUser();
        switch (alert.getStatus()) {
            case RAISED -> markAcknowledged(alert, guard);
            case ACKNOWLEDGED -> {
            }
            case RESPONDING -> throw new ApiException(ErrorCode.ALERT_ALREADY_TAKEN, "Security is already on the way.");
            case RESOLVED, CANCELLED -> throw new ApiException(ErrorCode.ALERT_CLOSED);
        }
        alert.setStatus(EmergencyAlert.Status.RESPONDING);
        alert.setRespondingAt(clock.instant());
        record(alert, "RESPONDING", "Security on the way", null, guard);
        notifyFlat(alert, "Security is on the way", guard.displayName() + " is coming to "
                + alert.getFlat().toRef().label() + ".", guard.getId());
        return toResponse(alert, true);
    }

    /** A guard closes the alert (note optional), or the office does (note required: it was not on site). */
    @Transactional
    public SafetyDtos.EmergencyAlertResponse resolve(UUID id, SafetyDtos.NoteRequest request) {
        EmergencyAlert alert = lockForResponder(id);
        String note = request == null ? null : Strings.trimToNull(request.note());
        boolean office = !actsAsGuard(alert.getSocietyId());
        if (office && note == null) {
            throw ApiException.field("note", "Say how the alert was resolved");
        }
        if (!alert.isOpen()) {
            throw new ApiException(ErrorCode.ALERT_CLOSED);
        }
        User guard = support.currentUser();
        if (alert.getAcknowledgedBy() == null) {
            alert.setAcknowledgedBy(guard);
            alert.setAcknowledgedAt(clock.instant());
        }
        alert.setStatus(EmergencyAlert.Status.RESOLVED);
        close(alert, guard, note);
        record(alert, "RESOLVED", office ? "Resolved by the society office" : "Resolved", note, guard);
        notifyFlat(alert, "SOS resolved", note != null ? note : guard.displayName() + " closed the alert.", guard.getId());
        if (office) {
            String label = alert.getFlat().toRef().label();
            notifications.notifyUsers(support.allGuards(alert.getSocietyId()), alert.getSocietyId(),
                    NotificationType.EMERGENCY_ALERT_UPDATE, "SOS at " + label + " resolved",
                    "Stand down: the society office closed the alert. " + note,
                    Notification.ReferenceType.EMERGENCY_ALERT, alert.getId());
            audit.record(alert.getSocietyId(), "EMERGENCY_ALERT_RESOLVED", "EMERGENCY_ALERT", alert.getId(),
                    "Resolved SOS from " + label, Map.of("category", alert.getCategory().name()));
        }
        return toResponse(alert, true);
    }

    /** The resident stands security down. */
    @Transactional
    public SafetyDtos.EmergencyAlertResponse cancel(UUID id, SafetyDtos.ReasonRequest request) {
        EmergencyAlert alert = alerts.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.ALERT_NOT_FOUND));
        access.ensureInScope(alert.getSocietyId(), ErrorCode.ALERT_NOT_FOUND);
        access.requireResidentFlat(alert.getFlat().getId(), Permission.EMERGENCY_RAISE);
        if (!alert.isOpen()) {
            throw new ApiException(ErrorCode.ALERT_CLOSED);
        }
        User resident = support.currentUser();
        String reason = request == null ? null : Strings.trimToNull(request.reason());
        alert.setStatus(EmergencyAlert.Status.CANCELLED);
        close(alert, resident, reason);
        record(alert, "CANCELLED", "Cancelled by " + resident.displayName(), reason, resident);
        String label = alert.getFlat().toRef().label();
        notifications.notifyUsers(support.allGuards(alert.getSocietyId()), alert.getSocietyId(),
                NotificationType.EMERGENCY_ALERT_UPDATE, "SOS cancelled at " + label,
                reason != null ? "Stand down. " + reason : "Stand down: the resident cancelled the alert.",
                Notification.ReferenceType.EMERGENCY_ALERT, alert.getId());
        notifyFlat(alert, "SOS cancelled", resident.displayName() + " cancelled the alert.", resident.getId());
        return toResponse(alert, true);
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Everyone in "My Family" other than the person raising the alert: the flat's other residents, and family
     * members who have a phone number or app access.
     */
    private List<String> householdToTell(UUID flatId, UUID raiserId) {
        List<String> names = new ArrayList<>();
        Set<UUID> seenUsers = new HashSet<>();
        seenUsers.add(raiserId);
        for (FlatMembership m : flatMemberships.findActiveForFlat(flatId)) {
            if (m.getOccupancy() != FlatMembership.Occupancy.FAMILY && seenUsers.add(m.getUser().getId())) {
                names.add(m.getUser().displayName());
            }
        }
        for (FamilyMember f : familyMembers.findVisibleForFlat(flatId)) {
            boolean reachable = f.getMobile() != null || f.isAppAccess();
            boolean isNew = f.getUserId() == null || seenUsers.add(f.getUserId());
            if (reachable && isNew && !raiserId.equals(f.getUserId())) {
                names.add(f.getName());
            }
        }
        return names;
    }

    private EmergencyAlert lockForGuard(UUID id) {
        EmergencyAlert alert = alerts.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.ALERT_NOT_FOUND));
        access.ensureInScope(alert.getSocietyId(), ErrorCode.ALERT_NOT_FOUND);
        access.requireGuard(alert.getSocietyId());
        access.require(alert.getSocietyId(), Permission.EMERGENCY_RESPOND);
        return alert;
    }

    /** A guard of the society (EMERGENCY_RESPOND), or the office (EMERGENCY_ALERT_MANAGE). */
    private EmergencyAlert lockForResponder(UUID id) {
        EmergencyAlert alert = alerts.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.ALERT_NOT_FOUND));
        access.ensureInScope(alert.getSocietyId(), ErrorCode.ALERT_NOT_FOUND);
        if (actsAsGuard(alert.getSocietyId())) {
            return alert;
        }
        if (access.hasPermission(alert.getSocietyId(), Permission.EMERGENCY_ALERT_MANAGE)) {
            return alert;
        }
        // Neither: a guard without the permission gets the guard error, everyone else ACCESS_DENIED.
        if (access.access().guardIn(alert.getSocietyId()).isPresent()) {
            access.require(alert.getSocietyId(), Permission.EMERGENCY_RESPOND);
        }
        access.require(alert.getSocietyId(), Permission.EMERGENCY_ALERT_MANAGE);
        return alert;
    }

    /** True when the caller responds as a guard of the society; otherwise they act for the office. */
    private boolean actsAsGuard(UUID societyId) {
        return access.access().guardIn(societyId).isPresent() && access.hasPermission(societyId, Permission.EMERGENCY_RESPOND);
    }

    private void requireVisible(EmergencyAlert alert) {
        access.ensureInScope(alert.getSocietyId(), ErrorCode.ALERT_NOT_FOUND);
        if (access.hasAnyPermission(alert.getSocietyId(), Permission.EMERGENCY_RESPOND, Permission.EMERGENCY_ALERT_VIEW)) {
            return;
        }
        if (!access.isResidentOf(alert.getFlat().getId())) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "This alert belongs to another flat.");
        }
        access.requireResidentFlat(alert.getFlat().getId(), Permission.EMERGENCY_RAISE);
    }

    private void markAcknowledged(EmergencyAlert alert, User guard) {
        alert.setStatus(EmergencyAlert.Status.ACKNOWLEDGED);
        alert.setAcknowledgedBy(guard);
        alert.setAcknowledgedAt(clock.instant());
        record(alert, "ACKNOWLEDGED", "Acknowledged by " + guard.displayName(), null, guard);
    }

    private void close(EmergencyAlert alert, User actor, String note) {
        alert.setClosedAt(clock.instant());
        alert.setClosedBy(actor.getId());
        alert.setClosingNote(note);
    }

    private void notifyFlat(EmergencyAlert alert, String title, String body, UUID exceptUserId) {
        notifications.notifyUsers(support.residentsOfExcept(alert.getFlat().getId(), exceptUserId), alert.getSocietyId(),
                NotificationType.EMERGENCY_ALERT_UPDATE, title, body, Notification.ReferenceType.EMERGENCY_ALERT,
                alert.getId());
    }

    private void record(EmergencyAlert alert, String type, String title, String description, User actor) {
        EmergencyAlertEvent event = new EmergencyAlertEvent();
        event.setAlertId(alert.getId());
        event.setSocietyId(alert.getSocietyId());
        event.setEventType(type);
        event.setStatus(alert.getStatus().name());
        event.setTitle(title);
        event.setDescription(description);
        event.setActorUserId(actor == null ? null : actor.getId());
        event.setActorName(actor == null ? "System" : actor.displayName());
        event.setOccurredAt(clock.instant());
        events.save(event);
    }

    private SafetyDtos.EmergencyAlertResponse toResponse(EmergencyAlert a, boolean details) {
        return new SafetyDtos.EmergencyAlertResponse(a.getId(), a.getCategory(), a.getStatus(), a.getFlat().toRef(),
                SafetySupport.person(a.getRaisedBy()), a.getRaisedAt(), a.getNote(), SafetySupport.person(a.getAcknowledgedBy()),
                a.getAcknowledgedAt(), a.getClosedAt(), a.getClosingNote(), List.copyOf(a.getNotifiedFamily()),
                details ? events.findByAlertIdOrderByOccurredAtAsc(a.getId()).stream().map(EmergencyAlertEvent::toTimeline).toList()
                        : List.of());
    }
}
