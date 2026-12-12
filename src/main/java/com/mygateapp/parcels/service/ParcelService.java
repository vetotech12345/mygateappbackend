package com.mygateapp.parcels.service;

import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.deliveries.entity.Delivery;
import com.mygateapp.exception.ApiError;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.flats.repository.FlatRepository;
import com.mygateapp.guards.entity.SocietyGate;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.parcels.dto.ParcelDtos;
import com.mygateapp.parcels.entity.Parcel;
import com.mygateapp.parcels.entity.ParcelEvent;
import com.mygateapp.parcels.locker.ParcelLockerGateway;
import com.mygateapp.parcels.repository.ParcelEventRepository;
import com.mygateapp.parcels.repository.ParcelRepository;
import com.mygateapp.safety.service.SafetySupport;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.GuardPermission;
import com.mygateapp.security.Permission;
import com.mygateapp.security.UserAccess;
import com.mygateapp.users.entity.User;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Parcels at the security desk (Part 2 §22). A guard on duty with the delivery toggle logs a parcel for a flat, or one is
 * kept when a resident asks to leave a delivery at the gate. The flat's residents see the collection code in the app;
 * the guard hands the parcel over only against that code, or gives it back to the courier. Wrong codes are counted and
 * {@value #MAX_CODE_FAILURES} block the code until a resident gets a new one. Residents see their flats' parcels, guards
 * (gate log) and the office (delivery log) the society's, without codes.
 */
@Service
public class ParcelService {

    static final int MAX_CODE_FAILURES = 5;

    private final ParcelRepository parcels;
    private final ParcelEventRepository events;
    private final FlatRepository flats;
    private final SafetySupport support;
    private final NotificationService notifications;
    private final AccessService access;
    private final ParcelCodes codes;
    private final ParcelLockerGateway lockers;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ParcelService(ParcelRepository parcels, ParcelEventRepository events, FlatRepository flats,
                         SafetySupport support, NotificationService notifications, AccessService access, ParcelCodes codes,
                         ParcelLockerGateway lockers, JdbcTemplate jdbc, Clock clock) {
        this.parcels = parcels;
        this.events = events;
        this.flats = flats;
        this.support = support;
        this.notifications = notifications;
        this.access = access;
        this.codes = codes;
        this.lockers = lockers;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** A wrong code: counted, so the transaction keeps the count although the request fails. */
    public static final class WrongCode extends ApiException {
        WrongCode(String message) {
            super(ErrorCode.PARCEL_CODE_WRONG, message, List.of(new ApiError.FieldViolation("code", message)));
        }
    }

    // ------------------------------------------------------------------- reads

    @Transactional(readOnly = true)
    public PageResponse<ParcelDtos.ParcelResponse> list(ParcelDtos.Scope scope, String q, UUID flatId, Integer page,
                                                        Integer size) {
        UUID societyId = access.currentSocietyId();
        Collection<UUID> visible = support.visibleFlats(societyId, Permission.DELIVERY_VIEW_OWN,
                Permission.DELIVERY_LOG_VIEW, Permission.GATE_LOG_VIEW);
        if (visible != null && visible.isEmpty()) {
            return PageResponse.of(List.of(), 0, Pages.of(page, size).getPageSize(), 0);
        }
        boolean pending = scope != ParcelDtos.Scope.HISTORY;
        Specification<Parcel> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("societyId"), societyId));
            Join<Parcel, Flat> flat = root.join("flat");
            if (visible != null) {
                predicates.add(flat.get("id").in(visible));
            }
            if (flatId != null) {
                predicates.add(cb.equal(flat.get("id"), flatId));
            }
            predicates.add(pending ? cb.equal(root.get("status"), Parcel.Status.RECEIVED)
                    : cb.notEqual(root.get("status"), Parcel.Status.RECEIVED));
            String like = Strings.likePattern(q);
            if (like != null) {
                predicates.add(cb.or(cb.like(cb.lower(root.get("courier")), like, '\\'),
                        cb.like(cb.lower(flat.get("flatNumber")), like, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("description"), "")), like, '\\')));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        Sort sort = pending ? Sort.by(Sort.Direction.DESC, "receivedAt") : Sort.by(Sort.Direction.DESC, "closedAt");
        return PageResponse.of(parcels.findAll(spec, Pages.of(page, size, sort.and(Sort.by("id")))),
                p -> toResponse(p, false));
    }

    @Transactional(readOnly = true)
    public ParcelDtos.ParcelResponse get(UUID id) {
        Parcel parcel = parcels.findById(id).orElseThrow(() -> new ApiException(ErrorCode.PARCEL_NOT_FOUND));
        access.ensureInScope(parcel.getSocietyId(), ErrorCode.PARCEL_NOT_FOUND);
        if (!access.hasAnyPermission(parcel.getSocietyId(), Permission.DELIVERY_LOG_VIEW, Permission.GATE_LOG_VIEW)) {
            if (!access.isResidentOf(parcel.getFlat().getId())) {
                throw new ApiException(ErrorCode.ACCESS_DENIED, "This parcel belongs to another flat.");
            }
            access.requireResidentFlat(parcel.getFlat().getId(), Permission.DELIVERY_VIEW_OWN);
        }
        return toResponse(parcel, true);
    }

    // ------------------------------------------------------------------- guard

    @Transactional
    public ParcelDtos.ParcelResponse receive(ParcelDtos.ReceiveRequest request) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.DELIVERY_ENTRY);
        Flat flat = flats.findById(request.flatId())
                .filter(f -> f.getSocietyId().equals(guard.societyId()) && f.isActive())
                .orElseThrow(() -> ApiException.field(ErrorCode.INVALID_FLAT, "flatId", ErrorCode.INVALID_FLAT.defaultMessage()));
        SocietyGate gate = support.gate(guard.gateId());
        User actor = support.currentUser();

        Parcel parcel = newParcel(flat, gate, request.courier().trim(),
                request.packageCount() == null ? 1 : request.packageCount(), Strings.trimToNull(request.description()));
        parcel.setReceivedBy(actor);
        parcels.save(parcel);
        record(parcel, "RECEIVED", "Received at " + gate.getName(), null, actor, gate.getId());
        announceArrival(parcel);
        return toResponse(parcel, true);
    }

    /**
     * The guard hands the parcel over against the code the flat's resident shows. A wrong code is counted (and kept:
     * the transaction is not rolled back for it); {@value #MAX_CODE_FAILURES} block the code.
     */
    @Transactional(noRollbackFor = WrongCode.class)
    public ParcelDtos.ParcelResponse handOver(UUID id, ParcelDtos.HandoverRequest request) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.DELIVERY_ENTRY);
        Parcel parcel = lockForGuard(id, guard);
        requireAtDesk(parcel);
        String code = request == null || request.code() == null ? "" : request.code().trim();
        if (!code.matches("\\d{6}")) {
            throw ApiException.field("code", "Enter the 6-digit collection code");
        }
        if (parcel.getCodeFailures() >= MAX_CODE_FAILURES) {
            throw new ApiException(ErrorCode.PARCEL_CODE_BLOCKED);
        }
        SocietyGate gate = support.gate(guard.gateId());
        User actor = support.currentUser();
        if (!codes.matches(parcel.getId(), parcel.getCodeVersion(), code)) {
            int failures = parcel.getCodeFailures() + 1;
            parcel.setCodeFailures(failures);
            int left = MAX_CODE_FAILURES - failures;
            record(parcel, "WRONG_CODE", "Wrong collection code entered at " + gate.getName(),
                    left == 0 ? "The code is blocked until a resident gets a new one." : null, actor, gate.getId());
            if (left == 0) {
                notifications.notifyUsers(support.residentsOf(parcel.getFlat().getId()), parcel.getSocietyId(),
                        NotificationType.PARCEL_UPDATE, "Collection code blocked: parcel from " + parcel.getCourier(),
                        "Wrong codes were tried at " + gate.getName() + ". Get a new code in the app to collect it.",
                        Notification.ReferenceType.PARCEL, parcel.getId());
                throw new WrongCode("Wrong code. The code is now blocked: a resident of the flat must get a new one "
                        + "in the app.");
            }
            throw new WrongCode(left == 1 ? "Wrong code. 1 try left." : "Wrong code. " + left + " tries left.");
        }
        String collectedBy = Strings.trimToNull(request.collectedBy());
        close(parcel, Parcel.Status.COLLECTED, actor, gate);
        parcel.setCollectedByName(collectedBy);
        record(parcel, "COLLECTED", "Collected at " + gate.getName(), null, actor, gate.getId());
        notifications.notifyUsers(support.residentsOf(parcel.getFlat().getId()), parcel.getSocietyId(),
                NotificationType.PARCEL_UPDATE, "Parcel from " + parcel.getCourier() + " collected",
                (collectedBy == null ? "Handed over" : "Handed over to " + collectedBy) + " at " + gate.getName()
                        + " by " + actor.displayName() + ".",
                Notification.ReferenceType.PARCEL, parcel.getId());
        return toResponse(parcel, true);
    }

    @Transactional
    public ParcelDtos.ParcelResponse returnToCourier(UUID id, ParcelDtos.ReturnRequest request) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.DELIVERY_ENTRY);
        String reason = request == null ? null : Strings.trimToNull(request.reason());
        if (reason == null) {
            throw ApiException.field("reason", "Say why the parcel goes back");
        }
        Parcel parcel = lockForGuard(id, guard);
        requireAtDesk(parcel);
        SocietyGate gate = support.gate(guard.gateId());
        User actor = support.currentUser();
        close(parcel, Parcel.Status.RETURNED, actor, gate);
        parcel.setReturnReason(reason);
        record(parcel, "RETURNED", "Returned to the courier", reason, actor, gate.getId());
        notifications.notifyUsers(support.residentsOf(parcel.getFlat().getId()), parcel.getSocietyId(),
                NotificationType.PARCEL_UPDATE, "Parcel from " + parcel.getCourier() + " returned to the courier",
                "Reason: " + reason, Notification.ReferenceType.PARCEL, parcel.getId());
        return toResponse(parcel, true);
    }

    // ---------------------------------------------------------------- resident

    /** A resident of the flat replaces the code (it was shared too widely, or it is blocked by wrong tries). */
    @Transactional
    public ParcelDtos.ParcelResponse newCode(UUID id) {
        Parcel parcel = parcels.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.PARCEL_NOT_FOUND));
        access.ensureInScope(parcel.getSocietyId(), ErrorCode.PARCEL_NOT_FOUND);
        if (!access.isResidentOf(parcel.getFlat().getId())) {
            throw new ApiException(ErrorCode.NOT_FLAT_RESIDENT, "Only the flat's residents can change its parcel codes.");
        }
        access.requireResidentFlat(parcel.getFlat().getId(), Permission.DELIVERY_DECIDE);
        if (parcel.getStatus() != Parcel.Status.RECEIVED) {
            throw new ApiException(ErrorCode.PARCEL_CLOSED);
        }
        parcel.setCodeVersion(parcel.getCodeVersion() + 1);
        parcel.setCodeFailures(0);
        record(parcel, "NEW_CODE", "New collection code", "The previous code no longer works.", support.currentUser(), null);
        if (parcel.getStorage() == Parcel.Storage.LOCKER) {
            lockers.codeIssued(parcel.getSocietyId(), parcel.getId(), parcel.getLockerRef(), currentCode(parcel));
        }
        return toResponse(parcel, true);
    }

    // -------------------------------------------------------------- deliveries

    /**
     * A resident asked to leave a delivery at the gate: the guard who registered it keeps the parcel at that gate's
     * desk, and the flat gets its collection code. Runs inside the delivery decision.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void keepFromDelivery(Delivery delivery) {
        if (parcels.existsByDeliveryId(delivery.getId())) {
            return;
        }
        SocietyGate gate = delivery.getGate();
        Parcel parcel = newParcel(delivery.getFlat(), gate, delivery.getCompany(), delivery.getPackageCount(), null);
        parcel.setDeliveryId(delivery.getId());
        parcel.setReceivedBy(delivery.getCreatedBy());
        parcels.save(parcel);
        record(parcel, "RECEIVED", "Kept at " + gate.getName(), "The resident asked to leave it at the gate.",
                delivery.getCreatedBy(), gate.getId());
        announceArrival(parcel);
    }

    // ------------------------------------------------------- parcel lockers

    /**
     * For a parcel locker adapter (none is connected yet, see {@link ParcelLockerGateway}): a courier put a parcel for
     * the flat into compartment {@code lockerRef} near {@code gateId}. The adapter has authenticated the vendor.
     */
    @Transactional
    public ParcelDtos.ParcelResponse lockerDeposit(UUID flatId, UUID gateId, String courier, int packageCount,
                                                   String lockerRef) {
        Flat flat = flats.findById(flatId).filter(Flat::isActive)
                .orElseThrow(() -> new ApiException(ErrorCode.INVALID_FLAT));
        SocietyGate gate = support.gate(gateId);
        if (!gate.getSocietyId().equals(flat.getSocietyId()) || Strings.trimToNull(lockerRef) == null) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "The locker and the flat must belong to one society.");
        }
        Parcel parcel = newParcel(flat, gate, courier.trim(), packageCount, null);
        parcel.setStorage(Parcel.Storage.LOCKER);
        parcel.setLockerRef(lockerRef.trim());
        parcels.save(parcel);
        record(parcel, "RECEIVED", "Put into locker " + parcel.getLockerRef(), null, null, gate.getId());
        lockers.codeIssued(parcel.getSocietyId(), parcel.getId(), parcel.getLockerRef(), currentCode(parcel));
        announceArrival(parcel);
        return toResponse(parcel, true, false);
    }

    /** For a parcel locker adapter: the compartment was opened with the parcel's code. */
    @Transactional
    public ParcelDtos.ParcelResponse lockerPickup(UUID parcelId) {
        Parcel parcel = parcels.findByIdForUpdate(parcelId).orElseThrow(() -> new ApiException(ErrorCode.PARCEL_NOT_FOUND));
        if (parcel.getStorage() != Parcel.Storage.LOCKER) {
            throw new ApiException(ErrorCode.PARCEL_NOT_FOUND);
        }
        if (parcel.getStatus() != Parcel.Status.RECEIVED) {
            return toResponse(parcel, true, false);
        }
        close(parcel, Parcel.Status.COLLECTED, null, null);
        record(parcel, "COLLECTED", "Collected from locker " + parcel.getLockerRef(), null, null, parcel.getGate().getId());
        lockers.released(parcel.getSocietyId(), parcel.getId(), parcel.getLockerRef());
        notifications.notifyUsers(support.residentsOf(parcel.getFlat().getId()), parcel.getSocietyId(),
                NotificationType.PARCEL_UPDATE, "Parcel from " + parcel.getCourier() + " collected",
                "Taken from locker " + parcel.getLockerRef() + " with the collection code.",
                Notification.ReferenceType.PARCEL, parcel.getId());
        return toResponse(parcel, true, false);
    }

    // --------------------------------------------------------------- retention

    /**
     * Retention: removes the description and the collector's name from parcels closed longer ago than the society's
     * visitor retention period. The history (who acted: staff and the flat's residents) stays, like a delivery's.
     */
    @Transactional
    public int anonymizeExpired(Instant now) {
        return jdbc.update("""
                UPDATE parcels p
                   SET description = NULL, collected_by_name = NULL, anonymized_at = ?, version = p.version + 1
                  FROM society_settings s
                 WHERE s.society_id = p.society_id AND p.anonymized_at IS NULL AND p.status <> 'RECEIVED'
                   AND p.closed_at < ?::timestamptz - make_interval(days => s.visitor_retention_days)
                """, Timestamp.from(now), Timestamp.from(now));
    }

    // ------------------------------------------------------------------ helpers

    private Parcel newParcel(Flat flat, SocietyGate gate, String courier, int packageCount, String description) {
        Parcel parcel = new Parcel();
        parcel.setSocietyId(flat.getSocietyId());
        parcel.setFlat(flat);
        parcel.setGate(gate);
        parcel.setCourier(courier);
        parcel.setPackageCount(packageCount);
        parcel.setDescription(description);
        parcel.setStatus(Parcel.Status.RECEIVED);
        parcel.setReceivedAt(clock.instant());
        return parcel;
    }

    private void announceArrival(Parcel parcel) {
        String where = parcel.getStorage() == Parcel.Storage.LOCKER ? "locker " + parcel.getLockerRef()
                : "the " + parcel.getGate().getName();
        notifications.notifyUsers(support.residentsOf(parcel.getFlat().getId()), parcel.getSocietyId(),
                NotificationType.PARCEL_UPDATE, "Parcel from " + parcel.getCourier() + " is at " + where,
                parcel.getStorage() == Parcel.Storage.LOCKER ? "Open the locker with the collection code in the app."
                        : "Show the collection code in the app at the security desk to collect it.",
                Notification.ReferenceType.PARCEL, parcel.getId());
    }

    private void close(Parcel parcel, Parcel.Status status, User actor, SocietyGate gate) {
        parcel.setStatus(status);
        parcel.setClosedAt(clock.instant());
        parcel.setClosedBy(actor);
        parcel.setClosedGate(gate);
    }

    private Parcel lockForGuard(UUID id, UserAccess.GuardAccess guard) {
        Parcel parcel = parcels.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.PARCEL_NOT_FOUND));
        if (!parcel.getSocietyId().equals(guard.societyId())) {
            throw new ApiException(ErrorCode.PARCEL_NOT_FOUND);
        }
        return parcel;
    }

    private static void requireAtDesk(Parcel parcel) {
        if (parcel.getStatus() != Parcel.Status.RECEIVED) {
            throw new ApiException(ErrorCode.PARCEL_CLOSED, parcel.getStatus() == Parcel.Status.COLLECTED
                    ? "This parcel was already collected." : "This parcel was returned to the courier.");
        }
        if (parcel.getStorage() == Parcel.Storage.LOCKER) {
            throw new ApiException(ErrorCode.PARCEL_IN_LOCKER);
        }
    }

    private String currentCode(Parcel parcel) {
        return codes.codeFor(parcel.getId(), parcel.getCodeVersion());
    }

    private void record(Parcel parcel, String type, String title, String description, User actor, UUID gateId) {
        ParcelEvent event = new ParcelEvent();
        event.setParcelId(parcel.getId());
        event.setSocietyId(parcel.getSocietyId());
        event.setEventType(type);
        event.setStatus(parcel.getStatus().name());
        event.setTitle(title);
        event.setDescription(description);
        event.setActorUserId(actor == null ? null : actor.getId());
        event.setActorName(actor == null ? (parcel.getStorage() == Parcel.Storage.LOCKER ? "Parcel locker" : "System")
                : actor.displayName());
        event.setGateId(gateId);
        event.setOccurredAt(clock.instant());
        events.save(event);
    }

    private ParcelDtos.ParcelResponse toResponse(Parcel p, boolean withHistory) {
        return toResponse(p, withHistory, access.isResidentOf(p.getFlat().getId()));
    }

    /**
     * The code goes only to the flat's residents ({@code forFlat}), while the parcel waits and the code is not blocked.
     * Calls without a signed-in user (parcel lockers) pass false.
     */
    private ParcelDtos.ParcelResponse toResponse(Parcel p, boolean withHistory, boolean forFlat) {
        boolean waiting = p.getStatus() == Parcel.Status.RECEIVED;
        boolean blocked = waiting && p.getCodeFailures() >= MAX_CODE_FAILURES;
        String code = waiting && !blocked && forFlat ? currentCode(p) : null;
        return new ParcelDtos.ParcelResponse(p.getId(), p.getFlat().toRef(), p.getGate().toRef(), p.getCourier(),
                p.getPackageCount(), p.getDescription(), p.getStatus(), p.getStorage(), p.getLockerRef(),
                p.getReceivedAt(), p.getReceivedBy() == null ? null : p.getReceivedBy().displayName(), p.getDeliveryId(),
                code, blocked, p.getClosedAt(), p.getClosedBy() == null ? null : p.getClosedBy().displayName(),
                p.getClosedGate() == null ? null : p.getClosedGate().toRef(), p.getCollectedByName(), p.getReturnReason(),
                withHistory ? events.findByParcelIdOrderByOccurredAtAsc(p.getId()).stream().map(ParcelEvent::toTimeline).toList()
                        : List.of());
    }
}
