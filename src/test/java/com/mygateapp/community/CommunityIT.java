package com.mygateapp.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** Polls, events, the resident directory and app feedback, with the JSON shapes the Flutter app parses. */
class CommunityIT extends IntegrationTest {

    @Autowired
    MutableClock clock;

    World world;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Community Society");
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private List<String> notificationTypes(String token) throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/notifications?size=50", null, token);
        return StreamSupport.stream(page.get("content").spliterator(), false).map(n -> n.get("type").asString()).toList();
    }

    @Test
    void pollLifecycle() throws Exception {
        String closesAt = clock.instant().plus(Duration.ofDays(2)).toString();
        JsonNode poll = sendOk("POST", "/api/v1/polls", Map.of("question", "Should we repaint the lobby this year?",
                "options", List.of("Yes", "No", "Next year"), "closesAt", closesAt), world.resident101Token());
        String pollId = poll.get("id").asString();
        assertThat(poll.get("options")).hasSize(3);
        assertThat(poll.get("createdBy").get("name").asString()).isEqualTo("Aarav Mehta");
        assertThat(poll.get("myOptionId").isNull()).isTrue();
        // The app's PollDto requires createdAt in the create response.
        assertThat(poll.get("createdAt").isNull()).isFalse();
        assertThat(notificationTypes(world.resident102Token())).contains("POLL");

        String yes = poll.get("options").get(0).get("id").asString();
        String no = poll.get("options").get(1).get("id").asString();
        sendOk("POST", "/api/v1/polls/" + pollId + "/vote", Map.of("optionId", yes), world.resident102Token());
        JsonNode changed = sendOk("POST", "/api/v1/polls/" + pollId + "/vote", Map.of("optionId", no), world.resident102Token());
        assertThat(changed.get("myOptionId").asString()).isEqualTo(no);
        assertThat(changed.get("options").get(0).get("votes").asLong()).isZero();
        assertThat(changed.get("options").get(1).get("votes").asLong()).isEqualTo(1);

        JsonNode open = sendOk("GET", "/api/v1/polls?scope=OPEN", null, world.resident101Token());
        assertThat(open.get("content")).hasSize(1);

        send("POST", "/api/v1/polls/" + pollId + "/close", null, world.resident102Token())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_POLL_CREATOR"));
        JsonNode closed = sendOk("POST", "/api/v1/polls/" + pollId + "/close", null, world.resident101Token());
        assertThat(closed.get("closedEarlyAt").isNull()).isFalse();
        send("POST", "/api/v1/polls/" + pollId + "/vote", Map.of("optionId", yes), world.resident101Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLL_CLOSED"));
        assertThat(sendOk("GET", "/api/v1/polls?scope=CLOSED", null, world.resident101Token()).get("content")).hasSize(1);
        assertThat(sendOk("GET", "/api/v1/polls?scope=OPEN", null, world.resident101Token()).get("content")).isEmpty();
    }

    @Test
    void pollValidationAndAccess() throws Exception {
        String closesAt = clock.instant().plus(Duration.ofDays(1)).toString();
        send("POST", "/api/v1/polls", Map.of("question", "Lift?", "options", List.of("Yes", "No"),
                "closesAt", closesAt), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("question"));
        send("POST", "/api/v1/polls", Map.of("question", "Should we change the lift timing?", "options", List.of("Yes", "yes"),
                "closesAt", closesAt), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("options"));
        send("POST", "/api/v1/polls", Map.of("question", "Should we change the lift timing?", "options", List.of("Yes", "No"),
                "closesAt", clock.instant().plus(Duration.ofMinutes(10)).toString()), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("closesAt"));
        // Residents and the office (COMMUNITY_VIEW, V16); guards are neither. Staff without COMMUNITY_VIEW are refused
        // in PermissionMatrixIT.
        send("GET", "/api/v1/polls", null, world.guardToken()).andExpect(status().isForbidden());
        send("GET", "/api/v1/events", null, world.guardToken()).andExpect(status().isForbidden());
        send("GET", "/api/v1/events", null, world.adminToken()).andExpect(status().isOk());
    }

    @Test
    void pollClosesOnItsOwn() throws Exception {
        JsonNode poll = sendOk("POST", "/api/v1/polls", Map.of("question", "Should we start a book club?",
                "options", List.of("Yes", "No"), "closesAt", clock.instant().plus(Duration.ofHours(2)).toString()),
                world.resident101Token());
        clock.advance(Duration.ofHours(3));
        send("POST", "/api/v1/polls/" + poll.get("id").asString() + "/vote",
                Map.of("optionId", poll.get("options").get(0).get("id").asString()), world.resident102Token())
                .andExpect(status().isConflict());
        assertThat(sendOk("GET", "/api/v1/polls?scope=CLOSED", null, world.resident101Token()).get("content")).hasSize(1);
    }

    @Test
    void eventLifecycle() throws Exception {
        Instant starts = clock.instant().plus(Duration.ofDays(3));
        JsonNode event = sendOk("POST", "/api/v1/events", Map.of("title", "Diwali celebration",
                "description", "Lights, food and music", "category", "FESTIVAL", "venue", "Clubhouse lawn",
                "startsAt", starts.toString(), "endsAt", starts.plus(Duration.ofHours(4)).toString()), world.resident101Token());
        String eventId = event.get("id").asString();
        assertThat(event.get("goingCount").asLong()).isEqualTo(1);
        assertThat(event.get("myPeople").asInt()).isEqualTo(1);
        assertThat(event.get("organizer").get("name").asString()).isEqualTo("Aarav Mehta");
        assertThat(notificationTypes(world.resident102Token())).contains("EVENT");

        JsonNode rsvp = sendOk("PUT", "/api/v1/events/" + eventId + "/rsvp", Map.of("people", 3), world.resident102Token());
        assertThat(rsvp.get("goingCount").asLong()).isEqualTo(4);
        assertThat(rsvp.get("myPeople").asInt()).isEqualTo(3);
        JsonNode withdrawn = sendOk("PUT", "/api/v1/events/" + eventId + "/rsvp", Map.of("people", 0), world.resident102Token());
        assertThat(withdrawn.get("goingCount").asLong()).isEqualTo(1);
        assertThat(withdrawn.get("myPeople").isNull()).isTrue();
        sendOk("PUT", "/api/v1/events/" + eventId + "/rsvp", Map.of("people", 2), world.resident102Token());

        assertThat(sendOk("GET", "/api/v1/events?scope=UPCOMING", null, world.resident102Token()).get("content")).hasSize(1);

        send("POST", "/api/v1/events/" + eventId + "/cancel", null, world.resident102Token())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_EVENT_ORGANIZER"));
        JsonNode cancelled = sendOk("POST", "/api/v1/events/" + eventId + "/cancel", null, world.resident101Token());
        assertThat(cancelled.get("cancelled").asBoolean()).isTrue();
        send("PUT", "/api/v1/events/" + eventId + "/rsvp", Map.of("people", 1), world.resident102Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EVENT_CLOSED"));
        assertThat(notificationTypes(world.resident102Token()).stream().filter("EVENT"::equals).count()).isEqualTo(2);
    }

    @Test
    void officeModeratesPollsAndEvents() throws Exception {
        JsonNode poll = sendOk("POST", "/api/v1/polls", Map.of("question", "Should we ban fireworks on the terrace?",
                "options", List.of("Yes", "No"), "closesAt", clock.instant().plus(Duration.ofDays(2)).toString()),
                world.resident101Token());
        String pollId = poll.get("id").asString();
        sendOk("POST", "/api/v1/polls/" + pollId + "/vote", Map.of("optionId", poll.get("options").get(0).get("id").asString()),
                world.resident102Token());

        // The office reads polls (it does not vote) and closes one early.
        JsonNode open = sendOk("GET", "/api/v1/polls?scope=OPEN", null, world.adminToken());
        assertThat(open.get("content")).hasSize(1);
        assertThat(open.get("content").get(0).get("myOptionId").isNull()).isTrue();
        assertThat(open.get("content").get(0).get("options").get(0).get("votes").asLong()).isEqualTo(1);
        send("POST", "/api/v1/polls/" + pollId + "/vote", Map.of("optionId", poll.get("options").get(0).get("id").asString()),
                world.adminToken()).andExpect(status().isForbidden());
        JsonNode closed = sendOk("POST", "/api/v1/polls/" + pollId + "/close", null, world.adminToken());
        assertThat(closed.get("closedEarlyAt").isNull()).isFalse();
        assertThat(closed.get("closedEarlyBy").get("name").asString()).isNotEqualTo("Aarav Mehta");
        assertThat(notificationTypes(world.resident101Token())).contains("POLL");
        send("POST", "/api/v1/polls/" + pollId + "/close", null, world.adminToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLL_CLOSED"));

        Instant starts = clock.instant().plus(Duration.ofDays(3));
        String eventId = sendOk("POST", "/api/v1/events", Map.of("title", "Holi on the lawn", "description", "Organic colours",
                "category", "FESTIVAL", "venue", "Clubhouse lawn", "startsAt", starts.toString(),
                "endsAt", starts.plus(Duration.ofHours(3)).toString()), world.resident101Token()).get("id").asString();
        sendOk("PUT", "/api/v1/events/" + eventId + "/rsvp", Map.of("people", 3), world.resident102Token());
        JsonNode upcoming = sendOk("GET", "/api/v1/events?scope=UPCOMING", null, world.adminToken()).get("content").get(0);
        assertThat(upcoming.get("goingCount").asLong()).isEqualTo(4);
        assertThat(upcoming.get("rsvpCount").asLong()).isEqualTo(2);

        // The office must give residents a reason.
        send("POST", "/api/v1/events/" + eventId + "/cancel", null, world.adminToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("reason"));
        JsonNode cancelled = sendOk("POST", "/api/v1/events/" + eventId + "/cancel",
                Map.of("reason", "Lawn is being re-turfed"), world.adminToken());
        assertThat(cancelled.get("cancelled").asBoolean()).isTrue();
        assertThat(cancelled.get("cancellationReason").asString()).isEqualTo("Lawn is being re-turfed");
        assertThat(cancelled.get("cancelledBy").isNull()).isFalse();
        assertThat(cancelled.get("cancelledAt").isNull()).isFalse();
        // The organizer and everyone who RSVP'd hear about it.
        assertThat(notificationTypes(world.resident101Token()).stream().filter("EVENT"::equals).count()).isEqualTo(1);
        assertThat(notificationTypes(world.resident102Token()).stream().filter("EVENT"::equals).count()).isEqualTo(2);
        assertThat(sendOk("GET", "/api/v1/audit-logs", null, world.adminToken()).toString())
                .contains("POLL_CLOSED_EARLY", "EVENT_CANCELLED");

        // A guard is neither a resident nor the office.
        send("GET", "/api/v1/polls", null, world.guardToken()).andExpect(status().isForbidden());
    }

    @Test
    void eventValidation() throws Exception {
        Instant starts = clock.instant().plus(Duration.ofDays(1));
        send("POST", "/api/v1/events", Map.of("title", "Yoga", "description", "", "category", "SPORTS", "venue", "Terrace",
                "startsAt", starts.toString(), "endsAt", starts.plus(Duration.ofHours(1)).toString()), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("title"));
        send("POST", "/api/v1/events", Map.of("title", "Yoga morning", "description", "", "category", "SPORTS",
                "venue", "Terrace", "startsAt", starts.toString(), "endsAt", starts.plus(Duration.ofDays(4)).toString()),
                world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("endsAt"));
        send("POST", "/api/v1/events", Map.of("title", "Yoga morning", "description", "", "category", "SPORTS",
                "venue", "Terrace", "startsAt", clock.instant().minus(Duration.ofHours(1)).toString(),
                "endsAt", clock.instant().plus(Duration.ofHours(1)).toString()), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("startsAt"));
    }

    @Test
    void directoryHidesNumbersUntilOptIn() throws Exception {
        JsonNode contacts = sendOk("GET", "/api/v1/directory/contacts", null, world.resident101Token());
        List<String> categories = StreamSupport.stream(contacts.spliterator(), false)
                .map(c -> c.get("category").asString()).toList();
        assertThat(categories).contains("SECURITY", "EMERGENCY");
        JsonNode guard = StreamSupport.stream(contacts.spliterator(), false)
                .filter(c -> c.get("category").asString().equals("SECURITY")).findFirst().orElseThrow();
        assertThat(guard.get("name").asString()).isEqualTo("Main Gate");
        assertThat(guard.get("phone").asString()).isEqualTo(world.guardMobile());

        assertThat(sendOk("GET", "/api/v1/directory/me", null, world.resident102Token()).get("showMobile").asBoolean()).isFalse();
        JsonNode before = sendOk("GET", "/api/v1/directory/residents?q=neha", null, world.resident101Token());
        assertThat(before.get("content")).hasSize(1);
        assertThat(before.get("content").get(0).get("mobile").isNull()).isTrue();
        assertThat(before.get("content").get(0).get("flat").get("label").asString()).isEqualTo("A-102");

        assertThat(sendOk("PUT", "/api/v1/directory/me", Map.of("showMobile", true), world.resident102Token())
                .get("showMobile").asBoolean()).isTrue();
        JsonNode after = sendOk("GET", "/api/v1/directory/residents?q=A-102", null, world.resident101Token());
        assertThat(after.get("content").get(0).get("mobile").asString()).isEqualTo(world.resident102Mobile());
        assertThat(sendOk("GET", "/api/v1/directory/residents", null, world.resident101Token()).get("totalElements").asLong())
                .isEqualTo(2);

        send("GET", "/api/v1/directory/residents", null, world.guardToken()).andExpect(status().isForbidden());
    }

    @Test
    void feedbackIsAcceptedFromResidentsAndGuards() throws Exception {
        JsonNode saved = sendOk("POST", "/api/v1/feedback", Map.of("message", "Love the new visitor screen!",
                "appVersion", "1.0.0", "platform", "ANDROID"), world.resident101Token());
        assertThat(saved.get("id").isNull()).isFalse();
        sendOk("POST", "/api/v1/feedback", Map.of("message", "Night mode would help at the gate.",
                "appVersion", "1.0.0", "platform", "ANDROID"), world.guardToken());
        send("POST", "/api/v1/feedback", Map.of("message", "Too short"), world.resident101Token())
                .andExpect(status().isBadRequest());
    }
}
