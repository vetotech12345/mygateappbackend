package com.mygateapp.notifications.service;

import com.mygateapp.common.Pages;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.audit.service.AuditService;
import com.mygateapp.notifications.dto.DeviceDtos;
import com.mygateapp.notifications.dto.NotificationResponse;
import com.mygateapp.security.Permission;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.entity.NotificationOutbox;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.repository.NotificationRepository;
import com.mygateapp.notifications.repository.OutboxRepository;
import com.mygateapp.security.AccessService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates in-app notifications and their push jobs in the caller's transaction (transactional outbox). Push delivery
 * happens after commit in {@link NotificationDispatcher}, so a rolled-back business change never notifies anyone.
 */
@Service
public class NotificationService {

    /** Domain event carrying the outbox ids written in the committing transaction. */
    public record OutboxCreated(List<UUID> outboxIds) {
    }

    private final NotificationRepository notifications;
    private final OutboxRepository outbox;
    private final JdbcTemplate jdbc;
    private final AccessService access;
    private final ApplicationEventPublisher events;
    private final AuditService audit;
    private final Clock clock;

    public NotificationService(NotificationRepository notifications, OutboxRepository outbox, JdbcTemplate jdbc,
                               AccessService access, ApplicationEventPublisher events,
                               AuditService audit, Clock clock) {
        this.notifications = notifications;
        this.outbox = outbox;
        this.jdbc = jdbc;
        this.access = access;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void notifyUsers(Collection<UUID> userIds, UUID societyId, NotificationType type, String title, String body,
                            Notification.ReferenceType referenceType, UUID referenceId) {
        send(userIds, societyId, type, title, body, referenceType, referenceId, false);
    }

    /**
     * "Not getting notifications? Test now": pushes a test notification to the caller's devices, even when they turned
     * general notifications off, so they can tell a phone or permission problem from a preference.
     */
    @Transactional
    public void sendTest() {
        UUID userId = access.currentUserId();
        UUID societyId = access.access().defaultSocietyId().orElse(null);
        send(List.of(userId), societyId, NotificationType.GENERAL, "Test notification",
                "Notifications are working on this phone.", null, null, true);
    }

    private void send(Collection<UUID> userIds, UUID societyId, NotificationType type, String title, String body,
                      Notification.ReferenceType referenceType, UUID referenceId, boolean ignorePreferences) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        List<UUID> outboxIds = new ArrayList<>();
        for (UUID userId : new LinkedHashSet<>(userIds)) {
            Notification notification = new Notification();
            notification.setUserId(userId);
            notification.setSocietyId(societyId);
            notification.setType(type);
            notification.setTitle(truncate(title, 150));
            notification.setBody(truncate(body == null ? "" : body, 500));
            notification.setReferenceType(referenceType);
            notification.setReferenceId(referenceId);
            notification.setCreatedAt(now);
            notifications.save(notification);

            NotificationOutbox job = new NotificationOutbox();
            job.setNotificationId(notification.getId());
            job.setCreatedAt(now);
            job.setNextAttemptAt(now);
            if (!ignorePreferences && !type.mandatory() && !isEnabled(userId, type)) {
                job.setStatus(NotificationOutbox.Status.SKIPPED);
                job.setLastError("Disabled in user preferences");
                job.setProcessedAt(now);
            }
            outbox.save(job);
            if (job.getStatus() == NotificationOutbox.Status.PENDING) {
                outboxIds.add(job.getId());
            }
        }
        if (!outboxIds.isEmpty()) {
            events.publishEvent(new OutboxCreated(outboxIds));
        }
    }

    // ----------------------------------------------------------------- user API

    @Transactional(readOnly = true)
    public PageResponse<NotificationResponse> list(Integer page, Integer size) {
        UUID userId = access.currentUserId();
        var found = notifications.findByUserIdOrderByCreatedAtDesc(userId, Pages.of(page, size));
        Map<UUID, NotificationOutbox.Status> statuses = new java.util.HashMap<>();
        if (found.hasContent()) {
            outbox.findByNotificationIdIn(found.getContent().stream().map(Notification::getId).toList())
                    .forEach(job -> statuses.put(job.getNotificationId(), job.getStatus()));
        }
        return PageResponse.of(found, n -> NotificationResponse.of(n, statuses.get(n.getId())));
    }

    /**
     * Society office: one announcement pushed to every active member of the chosen group (residents, guards, office
     * staff or all). Needs NOTICE_PUBLISH in that society; inactive accounts and other societies are never reached.
     */
    @Transactional
    public DeviceDtos.BroadcastResponse broadcast(DeviceDtos.BroadcastRequest request) {
        UUID societyId = access.resolveSocietyId(request.societyId());
        access.require(societyId, Permission.NOTICE_PUBLISH);
        String types = switch (request.audience()) {
            case ALL -> "'RESIDENT', 'GUARD', 'ADMIN'";
            case RESIDENTS -> "'RESIDENT'";
            case GUARDS -> "'GUARD'";
            case STAFF -> "'ADMIN'";
        };
        List<UUID> recipients = jdbc.queryForList("""
                SELECT DISTINCT sm.user_id FROM society_memberships sm
                JOIN roles r ON r.code = sm.role_code
                JOIN users u ON u.id = sm.user_id
                WHERE sm.society_id = ? AND sm.status = 'ACTIVE' AND u.status = 'ACTIVE'
                  AND r.base_type IN (%s)
                """.formatted(types), UUID.class, societyId);
        send(recipients, societyId, NotificationType.ANNOUNCEMENT, request.title().trim(), request.body().trim(),
                null, null, false);
        audit.record(societyId, "NOTIFICATION_BROADCAST", "NOTIFICATION", null,
                "Announcement sent to " + recipients.size() + " people",
                Map.of("audience", request.audience().name(), "title", request.title().trim()));
        return new DeviceDtos.BroadcastResponse(recipients.size());
    }

    @Transactional(readOnly = true)
    public long unreadCount() {
        return notifications.countByUserIdAndReadAtIsNull(access.currentUserId());
    }

    @Transactional
    public void markRead(UUID id) {
        Notification notification = notifications.findByIdAndUserId(id, access.currentUserId())
                .orElseThrow(() -> new ApiException(ErrorCode.NOTIFICATION_NOT_FOUND));
        if (notification.getReadAt() == null) {
            notification.setReadAt(clock.instant());
        }
    }

    @Transactional
    public void markAllRead() {
        notifications.markAllRead(access.currentUserId(), clock.instant());
    }

    // ------------------------------------------------------------- preferences

    @Transactional(readOnly = true)
    public Map<NotificationType, Boolean> preferences() {
        return loadPreferences(access.currentUserId());
    }

    /** Keeps the entries whose key is a known {@link NotificationType}; others (from newer clients) are dropped. */
    public static Map<NotificationType, Boolean> knownTypes(Map<String, Boolean> raw) {
        Map<NotificationType, Boolean> result = new EnumMap<>(NotificationType.class);
        if (raw == null) {
            return result;
        }
        raw.forEach((key, enabled) -> {
            if (key == null || enabled == null) {
                return;
            }
            try {
                result.put(NotificationType.valueOf(key.trim()), enabled);
            } catch (IllegalArgumentException ignored) {
                // a type this server does not know yet
            }
        });
        return result;
    }

    @Transactional
    public Map<NotificationType, Boolean> updatePreferences(Map<NotificationType, Boolean> changes) {
        UUID userId = access.currentUserId();
        changes.forEach((type, enabled) -> {
            if (type == null || enabled == null || type.mandatory()) {
                return;
            }
            jdbc.update("""
                    INSERT INTO notification_preferences (user_id, notification_type, enabled) VALUES (?, ?, ?)
                    ON CONFLICT (user_id, notification_type) DO UPDATE SET enabled = EXCLUDED.enabled
                    """, userId, type.name(), enabled);
        });
        return loadPreferences(userId);
    }

    private Map<NotificationType, Boolean> loadPreferences(UUID userId) {
        Map<NotificationType, Boolean> result = new EnumMap<>(NotificationType.class);
        for (NotificationType type : NotificationType.values()) {
            result.put(type, true);
        }
        jdbc.query("SELECT notification_type, enabled FROM notification_preferences WHERE user_id = ?", rs -> {
            try {
                NotificationType type = NotificationType.valueOf(rs.getString(1));
                result.put(type, type.mandatory() || rs.getBoolean(2));
            } catch (IllegalArgumentException ignored) {
                // a type removed from the enum
            }
        }, userId);
        return result;
    }

    private boolean isEnabled(UUID userId, NotificationType type) {
        List<Boolean> values = jdbc.queryForList(
                "SELECT enabled FROM notification_preferences WHERE user_id = ? AND notification_type = ?",
                Boolean.class, userId, type.name());
        return values.isEmpty() || Boolean.TRUE.equals(values.getFirst());
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
