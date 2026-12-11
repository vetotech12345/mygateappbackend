package com.mygateapp.notifications.dto;

import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.entity.NotificationOutbox;
import com.mygateapp.notifications.enums.NotificationType;
import java.time.Instant;
import java.util.UUID;

/**
 * Matches the Flutter {@code NotificationDto}. {@code pushStatus} (PENDING, SENT, FAILED, SKIPPED) tells whether the
 * push reached a device; null when no push was attempted.
 */
public record NotificationResponse(
        UUID id,
        NotificationType type,
        String title,
        String body,
        Instant createdAt,
        boolean read,
        UUID referenceId,
        Notification.ReferenceType referenceType,
        NotificationOutbox.Status pushStatus) {

    public static NotificationResponse of(Notification n) {
        return of(n, null);
    }

    public static NotificationResponse of(Notification n, NotificationOutbox.Status pushStatus) {
        return new NotificationResponse(n.getId(), n.getType(), n.getTitle(), n.getBody(), n.getCreatedAt(),
                n.getReadAt() != null, n.getReferenceId(), n.getReferenceType(), pushStatus);
    }
}
