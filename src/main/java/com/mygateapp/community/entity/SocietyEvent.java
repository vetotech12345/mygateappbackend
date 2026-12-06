package com.mygateapp.community.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.users.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** A society event announced by a resident. Head counts are in {@code event_rsvps}. */
@Entity
@Table(name = "society_events")
@Getter
@Setter
public class SocietyEvent extends VersionedEntity {

    /** Codes match the Flutter {@code EventCategory} enum. */
    public enum Category { FESTIVAL, MEETING, SPORTS, KIDS, WORKSHOP, OTHER }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @Column(name = "title", nullable = false, length = 80)
    private String title;

    @Column(name = "description", nullable = false, length = 1000)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 20)
    private Category category;

    @Column(name = "venue", nullable = false, length = 80)
    private String venue;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "ends_at", nullable = false)
    private Instant endsAt;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organizer_id", nullable = false)
    private User organizer;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    /** The organizer, or someone from the office who cancelled it. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cancelled_by")
    private User cancelledBy;

    @Column(name = "cancellation_reason", length = 200)
    private String cancellationReason;

    /** RSVPs are accepted until the event is cancelled or over. */
    public boolean isOpenAt(Instant now) {
        return cancelledAt == null && now.isBefore(endsAt);
    }
}
