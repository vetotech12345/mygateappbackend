package com.mygateapp.community.service;

import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.community.dto.CommunityDtos;
import com.mygateapp.community.entity.SocietyEvent;
import com.mygateapp.community.repository.SocietyEventRepository;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Society events announced by residents, with head-count RSVPs. Residents only. */
@Service
public class EventService {

    static final int TITLE_MIN = 5;
    static final int TITLE_MAX = 80;
    static final int VENUE_MIN = 2;
    static final int VENUE_MAX = 80;
    static final Duration MAX_LENGTH = Duration.ofDays(3);
    static final Duration MAX_ADVANCE = Duration.ofDays(180);
    /** Allowance for the time between the app picking the start time and the request arriving. */
    static final Duration CLOCK_GRACE = Duration.ofMinutes(2);

    private final SocietyEventRepository events;
    private final UserRepository users;
    private final SocietyResidents residents;
    private final NotificationService notifications;
    private final AccessService access;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final Clock clock;

    public EventService(SocietyEventRepository events, UserRepository users, SocietyResidents residents,
                        NotificationService notifications, AccessService access, JdbcTemplate jdbc,
                        NamedParameterJdbcTemplate namedJdbc, Clock clock) {
        this.events = events;
        this.users = users;
        this.residents = residents;
        this.notifications = notifications;
        this.access = access;
        this.jdbc = jdbc;
        this.namedJdbc = namedJdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<CommunityDtos.EventResponse> list(CommunityDtos.EventScope scope, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.COMMUNITY_PARTICIPATE);
        Instant now = clock.instant();
        Page<SocietyEvent> result = scope == CommunityDtos.EventScope.PAST
                ? events.findPast(societyId, now, Pages.of(page, size))
                : events.findUpcoming(societyId, now, Pages.of(page, size));
        List<UUID> ids = result.getContent().stream().map(SocietyEvent::getId).toList();
        Map<UUID, Long> going = goingCounts(ids);
        Map<UUID, Integer> mine = myPeople(ids);
        return PageResponse.of(result, e -> toResponse(e, going, mine));
    }

    @Transactional(readOnly = true)
    public CommunityDtos.EventResponse get(UUID id) {
        SocietyEvent event = events.findById(id).orElseThrow(() -> new ApiException(ErrorCode.EVENT_NOT_FOUND));
        requireParticipant(event);
        return toResponse(event);
    }

    @Transactional
    public CommunityDtos.EventResponse create(CommunityDtos.CreateEventRequest request) {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.COMMUNITY_PARTICIPATE);
        Instant now = clock.instant();
        String title = request.title().trim();
        if (title.length() < TITLE_MIN || title.length() > TITLE_MAX) {
            throw ApiException.field("title", "The title must be " + TITLE_MIN + "-" + TITLE_MAX + " characters");
        }
        String venue = request.venue().trim();
        if (venue.length() < VENUE_MIN || venue.length() > VENUE_MAX) {
            throw ApiException.field("venue", "The venue must be " + VENUE_MIN + "-" + VENUE_MAX + " characters");
        }
        if (!request.startsAt().isAfter(now.minus(CLOCK_GRACE))) {
            throw ApiException.field("startsAt", "The event must start in the future");
        }
        if (request.startsAt().isAfter(now.plus(MAX_ADVANCE))) {
            throw ApiException.field("startsAt", "Events can be announced at most 6 months ahead");
        }
        if (!request.endsAt().isAfter(request.startsAt())) {
            throw ApiException.field("endsAt", "The event must end after it starts");
        }
        if (Duration.between(request.startsAt(), request.endsAt()).compareTo(MAX_LENGTH) > 0) {
            throw ApiException.field("endsAt", "An event can last at most 3 days");
        }
        User organizer = currentUser();
        SocietyEvent event = new SocietyEvent();
        event.setSocietyId(societyId);
        event.setTitle(title);
        String description = Strings.trimToNull(request.description());
        event.setDescription(description == null ? "" : description);
        event.setCategory(request.category());
        event.setVenue(venue);
        event.setStartsAt(request.startsAt());
        event.setEndsAt(request.endsAt());
        event.setOrganizer(organizer);
        // Flushed so the organizer's RSVP (plain SQL) can reference the new row.
        events.saveAndFlush(event);
        upsertRsvp(event.getId(), organizer.getId(), 1);
        notifications.notifyUsers(residents.activeUserIdsExcept(societyId, organizer.getId()), societyId,
                NotificationType.EVENT, "New event: " + title,
                venue + " · organised by " + organizer.displayName() + ". Tap to RSVP.",
                Notification.ReferenceType.EVENT, event.getId());
        return toResponse(event);
    }

    /** Sets the caller's head count; 0 withdraws. */
    @Transactional
    public CommunityDtos.EventResponse rsvp(UUID id, CommunityDtos.RsvpRequest request) {
        SocietyEvent event = lock(id);
        if (!event.isOpenAt(clock.instant())) {
            throw new ApiException(ErrorCode.EVENT_CLOSED);
        }
        UUID userId = access.currentUserId();
        if (request.people() == 0) {
            jdbc.update("DELETE FROM event_rsvps WHERE event_id = ? AND user_id = ?", event.getId(), userId);
        } else {
            upsertRsvp(event.getId(), userId, request.people());
        }
        return toResponse(event);
    }

    /** Organizer only. Tells everyone who RSVP'd. */
    @Transactional
    public CommunityDtos.EventResponse cancel(UUID id) {
        SocietyEvent event = lock(id);
        UUID userId = access.currentUserId();
        if (!event.getOrganizer().getId().equals(userId)) {
            throw new ApiException(ErrorCode.NOT_EVENT_ORGANIZER);
        }
        if (!event.isOpenAt(clock.instant())) {
            throw new ApiException(ErrorCode.EVENT_CLOSED);
        }
        event.setCancelledAt(clock.instant());
        List<UUID> attendees = jdbc.queryForList("SELECT user_id FROM event_rsvps WHERE event_id = ? AND user_id <> ?",
                UUID.class, event.getId(), userId);
        notifications.notifyUsers(attendees, event.getSocietyId(), NotificationType.EVENT,
                "Event cancelled: " + event.getTitle(), event.getOrganizer().displayName() + " cancelled this event.",
                Notification.ReferenceType.EVENT, event.getId());
        return toResponse(event);
    }

    // ------------------------------------------------------------------ helpers

    private SocietyEvent lock(UUID id) {
        SocietyEvent event = events.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.EVENT_NOT_FOUND));
        requireParticipant(event);
        return event;
    }

    private void requireParticipant(SocietyEvent event) {
        access.ensureInScope(event.getSocietyId(), ErrorCode.EVENT_NOT_FOUND);
        access.require(event.getSocietyId(), Permission.COMMUNITY_PARTICIPATE);
    }

    private void upsertRsvp(UUID eventId, UUID userId, int people) {
        jdbc.update("""
                INSERT INTO event_rsvps (event_id, user_id, people, updated_at) VALUES (?, ?, ?, ?)
                ON CONFLICT (event_id, user_id) DO UPDATE SET people = EXCLUDED.people, updated_at = EXCLUDED.updated_at
                """, eventId, userId, people, Timestamp.from(clock.instant()));
    }

    private Map<UUID, Long> goingCounts(Collection<UUID> eventIds) {
        Map<UUID, Long> counts = new HashMap<>();
        if (eventIds.isEmpty()) {
            return counts;
        }
        namedJdbc.query("SELECT event_id, SUM(people) FROM event_rsvps WHERE event_id IN (:ids) GROUP BY event_id",
                new MapSqlParameterSource("ids", eventIds),
                rs -> {
                    counts.put(rs.getObject(1, UUID.class), rs.getLong(2));
                });
        return counts;
    }

    private Map<UUID, Integer> myPeople(Collection<UUID> eventIds) {
        Map<UUID, Integer> mine = new HashMap<>();
        if (eventIds.isEmpty()) {
            return mine;
        }
        namedJdbc.query("SELECT event_id, people FROM event_rsvps WHERE user_id = :userId AND event_id IN (:ids)",
                new MapSqlParameterSource("ids", eventIds).addValue("userId", access.currentUserId()),
                rs -> {
                    mine.put(rs.getObject(1, UUID.class), rs.getInt(2));
                });
        return mine;
    }

    private CommunityDtos.EventResponse toResponse(SocietyEvent event) {
        List<UUID> ids = List.of(event.getId());
        return toResponse(event, goingCounts(ids), myPeople(ids));
    }

    private static CommunityDtos.EventResponse toResponse(SocietyEvent e, Map<UUID, Long> going, Map<UUID, Integer> mine) {
        User organizer = e.getOrganizer();
        return new CommunityDtos.EventResponse(e.getId(), e.getTitle(), e.getDescription(), e.getCategory(), e.getVenue(),
                e.getStartsAt(), e.getEndsAt(), new Refs.UserRef(organizer.getId(), organizer.displayName()),
                e.getCreatedAt(), e.getCancelledAt() != null, going.getOrDefault(e.getId(), 0L), mine.get(e.getId()));
    }

    private User currentUser() {
        return users.findById(access.currentUserId()).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
    }
}
