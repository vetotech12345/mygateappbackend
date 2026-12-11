package com.mygateapp.guards.service;

import com.mygateapp.common.Pages;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.deliveries.service.DeliveryService;
import com.mygateapp.domesticstaff.service.DomesticStaffService;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.guards.dto.GateSyncDtos;
import com.mygateapp.guards.entity.GateOfflineAction;
import com.mygateapp.guards.entity.GateOfflineAction.Outcome;
import com.mygateapp.guards.repository.GateOfflineActionRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.GuardPermission;
import com.mygateapp.security.Permission;
import com.mygateapp.security.UserAccess;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import com.mygateapp.visitors.service.VisitorService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Guard offline mode (V21). A gate phone without network keeps recording exits and sends them here in batches when it
 * is back online. Each action is checked again as if it were sent live (the guard's permissions, the society, whether
 * the person is inside) and applied at the time it happened, in its own transaction, so one refusal does not undo the
 * rest. Every action is kept with its result; sending one again returns the stored result and changes nothing.
 *
 * <p>Entries are never accepted here: letting someone in needs the server at that moment (approvals, passes that may
 * have been revoked, society rules).
 */
@Service
public class GateOfflineSyncService {

    /** Older exits are refused: the office corrects the record instead. */
    static final Duration MAX_AGE = Duration.ofHours(24);

    private final AccessService access;
    private final GateOfflineActionRepository actions;
    private final UserRepository users;
    private final VisitorService visitors;
    private final DeliveryService deliveries;
    private final DomesticStaffService staff;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public GateOfflineSyncService(AccessService access, GateOfflineActionRepository actions, UserRepository users,
                                  VisitorService visitors, DeliveryService deliveries, DomesticStaffService staff,
                                  PlatformTransactionManager transactionManager, Clock clock) {
        this.access = access;
        this.actions = actions;
        this.users = users;
        this.visitors = visitors;
        this.deliveries = deliveries;
        this.staff = staff;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** Applies the batch in order; the results are in the same order. */
    public GateSyncDtos.SyncResponse sync(GateSyncDtos.SyncRequest request) {
        UUID societyId = access.currentSocietyId();
        UserAccess.GuardAccess guard = access.requireGuard(societyId);
        User user = users.findById(access.currentUserId()).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
        List<GateSyncDtos.ActionResult> results = new ArrayList<>(request.actions().size());
        for (GateSyncDtos.OfflineAction action : request.actions()) {
            results.add(process(guard, user, action));
        }
        return new GateSyncDtos.SyncResponse(results);
    }

    @Transactional(readOnly = true)
    public PageResponse<GateSyncDtos.OfflineActionResponse> list(Outcome outcome, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        // The office (visitor log) and the gate (gate log), as for the visitor list.
        if (!access.hasPermission(societyId, Permission.VISITOR_LOG_VIEW)
                && !access.hasPermission(societyId, Permission.GATE_LOG_VIEW)) {
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        }
        var pageable = Pages.of(page, size, Sort.by(Sort.Direction.DESC, "receivedAt"));
        Page<GateOfflineAction> found = outcome == null
                ? actions.findBySocietyId(societyId, pageable)
                : actions.findBySocietyIdAndOutcome(societyId, outcome, pageable);
        return PageResponse.of(found, GateSyncDtos.OfflineActionResponse::of);
    }

    private GateSyncDtos.ActionResult process(UserAccess.GuardAccess guard, User user, GateSyncDtos.OfflineAction action) {
        Optional<GateOfflineAction> known = actions.findByGuardIdAndClientActionId(guard.guardId(), action.clientActionId());
        if (known.isPresent()) {
            return GateSyncDtos.ActionResult.of(known.get(), true);
        }
        Instant receivedAt = clock.instant();
        try {
            return GateSyncDtos.ActionResult.of(transactions.execute(status -> apply(guard, user, action, receivedAt)), false);
        } catch (ApiException refused) {
            // The exit (if any) was rolled back; keep the refusal so the office can see it.
            try {
                return GateSyncDtos.ActionResult.of(transactions.execute(status -> store(guard, user, action, receivedAt,
                        Outcome.REJECTED, null, refused)), false);
            } catch (DataIntegrityViolationException raced) {
                return storedResult(guard, action, raced);
            }
        } catch (DataIntegrityViolationException raced) {
            return storedResult(guard, action, raced);
        }
    }

    /** Runs in one transaction with storing the action: a duplicate sent at the same moment rolls the exit back. */
    private GateOfflineAction apply(UserAccess.GuardAccess guard, User user, GateSyncDtos.OfflineAction action,
                                    Instant now) {
        if (action.occurredAt().isBefore(now.minus(MAX_AGE))) {
            throw new ApiException(ErrorCode.OFFLINE_ACTION_TOO_OLD);
        }
        // A phone clock running ahead never records an exit in the future.
        Instant at = action.occurredAt().isAfter(now) ? now : action.occurredAt();
        Optional<Instant> recorded = switch (action.type()) {
            case VISITOR_EXIT -> visitors.recordOfflineExit(action.targetId(), at,
                    access.requireGuardWith(GuardPermission.VISITOR_ENTRY));
            case DELIVERY_EXIT -> deliveries.recordOfflineExit(action.targetId(), at,
                    access.requireGuardWith(GuardPermission.DELIVERY_ENTRY));
            case STAFF_EXIT -> staff.recordOfflineCheckOut(action.targetId(), at,
                    access.requireGuardWith(GuardPermission.STAFF_ATTENDANCE));
        };
        return store(guard, user, action, now, recorded.isPresent() ? Outcome.APPLIED : Outcome.ALREADY_DONE,
                recorded.orElse(null), null);
    }

    private GateOfflineAction store(UserAccess.GuardAccess guard, User user, GateSyncDtos.OfflineAction action,
                                    Instant receivedAt, Outcome outcome, Instant appliedAt, ApiException refused) {
        GateOfflineAction entry = new GateOfflineAction();
        entry.setSocietyId(guard.societyId());
        entry.setGuardId(guard.guardId());
        entry.setGuardUserId(user.getId());
        entry.setGuardName(truncate(user.displayName(), 120));
        entry.setClientActionId(action.clientActionId());
        entry.setActionType(action.type());
        entry.setTargetId(action.targetId());
        entry.setGateId(guard.gateId());
        entry.setOccurredAt(action.occurredAt());
        entry.setAppliedAt(appliedAt);
        entry.setReceivedAt(receivedAt);
        entry.setOutcome(outcome);
        if (refused != null) {
            entry.setErrorCode(refused.code().name());
            entry.setMessage(truncate(refused.getMessage(), 300));
        }
        return actions.saveAndFlush(entry);
    }

    /** The same action was stored by a request running at the same time: answer with what it stored. */
    private GateSyncDtos.ActionResult storedResult(UserAccess.GuardAccess guard, GateSyncDtos.OfflineAction action,
                                                   DataIntegrityViolationException raced) {
        return actions.findByGuardIdAndClientActionId(guard.guardId(), action.clientActionId())
                .map(stored -> GateSyncDtos.ActionResult.of(stored, true))
                .orElseThrow(() -> raced);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
