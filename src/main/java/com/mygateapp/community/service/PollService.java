package com.mygateapp.community.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.common.Pages;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.community.dto.CommunityDtos;
import com.mygateapp.community.entity.Poll;
import com.mygateapp.community.entity.PollOption;
import com.mygateapp.community.repository.PollRepository;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Society polls started by residents. One vote per resident, changeable while the poll is open; the creator can
 * close it early. The office reads polls with COMMUNITY_VIEW and closes one early with COMMUNITY_MODERATE.
 */
@Service
public class PollService {

    static final int MIN_OPTIONS = 2;
    static final int MAX_OPTIONS = 5;
    static final int QUESTION_MIN = 10;
    static final int QUESTION_MAX = 200;
    static final int OPTION_MAX = 80;
    static final Duration MIN_DURATION = Duration.ofHours(1);
    static final Duration MAX_DURATION = Duration.ofDays(30);
    /** Allowance for the time between the app computing {@code closesAt} and the request arriving. */
    static final Duration CLOCK_GRACE = Duration.ofMinutes(5);

    private final PollRepository polls;
    private final UserRepository users;
    private final SocietyResidents residents;
    private final NotificationService notifications;
    private final AccessService access;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final Clock clock;

    public PollService(PollRepository polls, UserRepository users, SocietyResidents residents,
                       NotificationService notifications, AccessService access, AuditService audit,
                       JdbcTemplate jdbc, NamedParameterJdbcTemplate namedJdbc, Clock clock) {
        this.polls = polls;
        this.users = users;
        this.residents = residents;
        this.notifications = notifications;
        this.access = access;
        this.audit = audit;
        this.jdbc = jdbc;
        this.namedJdbc = namedJdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<CommunityDtos.PollResponse> list(CommunityDtos.PollScope scope, Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        access.requireAny(societyId, Permission.COMMUNITY_PARTICIPATE, Permission.COMMUNITY_VIEW);
        Instant now = clock.instant();
        Page<Poll> result = scope == CommunityDtos.PollScope.CLOSED
                ? polls.findClosed(societyId, now, Pages.of(page, size))
                : polls.findOpen(societyId, now, Pages.of(page, size));
        List<UUID> ids = result.getContent().stream().map(Poll::getId).toList();
        Map<UUID, Long> counts = voteCounts(ids);
        Map<UUID, UUID> mine = myVotes(ids);
        return PageResponse.of(result, p -> toResponse(p, counts, mine));
    }

    @Transactional(readOnly = true)
    public CommunityDtos.PollResponse get(UUID id) {
        Poll poll = polls.findById(id).orElseThrow(() -> new ApiException(ErrorCode.POLL_NOT_FOUND));
        access.ensureInScope(poll.getSocietyId(), ErrorCode.POLL_NOT_FOUND);
        access.requireAny(poll.getSocietyId(), Permission.COMMUNITY_PARTICIPATE, Permission.COMMUNITY_VIEW);
        return toResponse(poll);
    }

    @Transactional
    public CommunityDtos.PollResponse create(CommunityDtos.CreatePollRequest request) {
        UUID societyId = access.currentSocietyId();
        access.require(societyId, Permission.COMMUNITY_PARTICIPATE);
        Instant now = clock.instant();
        String question = request.question().trim();
        if (question.length() < QUESTION_MIN || question.length() > QUESTION_MAX) {
            throw ApiException.field("question", "The question must be " + QUESTION_MIN + "-" + QUESTION_MAX + " characters");
        }
        List<String> options = validOptions(request.options());
        if (request.closesAt().isBefore(now.plus(MIN_DURATION).minus(CLOCK_GRACE))
                || request.closesAt().isAfter(now.plus(MAX_DURATION).plus(CLOCK_GRACE))) {
            throw ApiException.field("closesAt", "A poll can run from 1 hour to 30 days");
        }
        User creator = currentUser();
        Poll poll = new Poll();
        poll.setSocietyId(societyId);
        poll.setQuestion(question);
        poll.setCreatedBy(creator);
        poll.setClosesAt(request.closesAt());
        options.forEach(poll::addOption);
        // Flushed so the insert sets createdAt before the response is built; the app requires it.
        polls.saveAndFlush(poll);
        notifications.notifyUsers(residents.activeUserIdsExcept(societyId, creator.getId()), societyId, NotificationType.POLL,
                "New poll: " + question, creator.displayName() + " asked the society. Tap to vote.",
                Notification.ReferenceType.POLL, poll.getId());
        return toResponse(poll);
    }

    /** Casts or changes the caller's vote. */
    @Transactional
    public CommunityDtos.PollResponse vote(UUID id, CommunityDtos.VoteRequest request) {
        Poll poll = lock(id);
        if (!poll.isOpenAt(clock.instant())) {
            throw new ApiException(ErrorCode.POLL_CLOSED);
        }
        boolean validOption = poll.getOptions().stream().anyMatch(o -> o.getId().equals(request.optionId()));
        if (!validOption) {
            throw ApiException.field("optionId", "Choose one of the poll's options");
        }
        jdbc.update("""
                INSERT INTO poll_votes (poll_id, user_id, option_id, voted_at) VALUES (?, ?, ?, ?)
                ON CONFLICT (poll_id, user_id) DO UPDATE SET option_id = EXCLUDED.option_id, voted_at = EXCLUDED.voted_at
                """, poll.getId(), access.currentUserId(), request.optionId(), Timestamp.from(clock.instant()));
        return toResponse(poll);
    }

    /** The creator, or the office (COMMUNITY_MODERATE), closes the poll before {@code closesAt}. */
    @Transactional
    public CommunityDtos.PollResponse close(UUID id) {
        Poll poll = polls.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.POLL_NOT_FOUND));
        UUID societyId = poll.getSocietyId();
        access.ensureInScope(societyId, ErrorCode.POLL_NOT_FOUND);
        access.requireAny(societyId, Permission.COMMUNITY_PARTICIPATE, Permission.COMMUNITY_MODERATE);
        boolean creator = poll.getCreatedBy().getId().equals(access.currentUserId())
                && access.hasPermission(societyId, Permission.COMMUNITY_PARTICIPATE);
        if (!creator && !access.hasPermission(societyId, Permission.COMMUNITY_MODERATE)) {
            throw new ApiException(ErrorCode.NOT_POLL_CREATOR);
        }
        Instant now = clock.instant();
        if (!poll.isOpenAt(now)) {
            throw new ApiException(ErrorCode.POLL_CLOSED);
        }
        poll.setClosedEarlyAt(now);
        poll.setClosedEarlyBy(currentUser());
        if (!creator) {
            notifications.notifyUsers(List.of(poll.getCreatedBy().getId()), societyId, NotificationType.POLL,
                    "Your poll was closed by the society office", poll.getQuestion(), Notification.ReferenceType.POLL,
                    poll.getId());
            audit.record(societyId, "POLL_CLOSED_EARLY", "POLL", poll.getId(), "Closed poll early: " + poll.getQuestion(),
                    Map.of());
        }
        return toResponse(poll);
    }

    // ------------------------------------------------------------------ helpers

    private Poll lock(UUID id) {
        Poll poll = polls.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.POLL_NOT_FOUND));
        requireParticipant(poll);
        return poll;
    }

    private void requireParticipant(Poll poll) {
        access.ensureInScope(poll.getSocietyId(), ErrorCode.POLL_NOT_FOUND);
        access.require(poll.getSocietyId(), Permission.COMMUNITY_PARTICIPATE);
    }

    private static List<String> validOptions(List<String> raw) {
        List<String> options = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String value : raw) {
            String option = value == null ? "" : value.trim();
            if (option.isEmpty() || option.length() > OPTION_MAX) {
                throw ApiException.field("options", "Each option must be 1-" + OPTION_MAX + " characters");
            }
            if (!seen.add(option.toLowerCase(Locale.ROOT))) {
                throw ApiException.field("options", "Options must be different from each other");
            }
            options.add(option);
        }
        if (options.size() < MIN_OPTIONS || options.size() > MAX_OPTIONS) {
            throw ApiException.field("options", "Add " + MIN_OPTIONS + " to " + MAX_OPTIONS + " options");
        }
        return options;
    }

    private Map<UUID, Long> voteCounts(Collection<UUID> pollIds) {
        Map<UUID, Long> counts = new HashMap<>();
        if (pollIds.isEmpty()) {
            return counts;
        }
        namedJdbc.query("SELECT option_id, COUNT(*) FROM poll_votes WHERE poll_id IN (:ids) GROUP BY option_id",
                new MapSqlParameterSource("ids", pollIds),
                rs -> {
                    counts.put(rs.getObject(1, UUID.class), rs.getLong(2));
                });
        return counts;
    }

    private Map<UUID, UUID> myVotes(Collection<UUID> pollIds) {
        Map<UUID, UUID> mine = new HashMap<>();
        if (pollIds.isEmpty()) {
            return mine;
        }
        namedJdbc.query("SELECT poll_id, option_id FROM poll_votes WHERE user_id = :userId AND poll_id IN (:ids)",
                new MapSqlParameterSource("ids", pollIds).addValue("userId", access.currentUserId()),
                rs -> {
                    mine.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class));
                });
        return mine;
    }

    private CommunityDtos.PollResponse toResponse(Poll poll) {
        List<UUID> ids = List.of(poll.getId());
        return toResponse(poll, voteCounts(ids), myVotes(ids));
    }

    private static CommunityDtos.PollResponse toResponse(Poll poll, Map<UUID, Long> counts, Map<UUID, UUID> mine) {
        List<CommunityDtos.PollOptionResponse> options = new ArrayList<>();
        for (PollOption option : poll.getOptions()) {
            options.add(new CommunityDtos.PollOptionResponse(option.getId(), option.getText(),
                    counts.getOrDefault(option.getId(), 0L)));
        }
        User creator = poll.getCreatedBy();
        User closedBy = poll.getClosedEarlyBy();
        return new CommunityDtos.PollResponse(poll.getId(), poll.getQuestion(), options,
                new Refs.UserRef(creator.getId(), creator.displayName()), poll.getCreatedAt(), poll.getClosesAt(),
                poll.getClosedEarlyAt(), closedBy == null ? null : new Refs.UserRef(closedBy.getId(), closedBy.displayName()),
                mine.get(poll.getId()));
    }

    private User currentUser() {
        return users.findById(access.currentUserId()).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
    }
}
