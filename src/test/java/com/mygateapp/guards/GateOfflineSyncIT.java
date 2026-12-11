package com.mygateapp.guards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** V21: guard offline mode. Exits recorded without network are sent later, checked again, applied once. */
class GateOfflineSyncIT extends IntegrationTest {

    private static final String SYNC = "/api/v1/gate/offline-actions";

    @Autowired
    MutableClock clock;

    World world;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Offline Gate Society");
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private String visitorInside(World w, String mobile, boolean enter) throws Exception {
        Instant now = clock.instant();
        String id = sendOk("POST", "/api/v1/visitor-invitations", Map.of("name", "Meera Nair", "mobile", mobile,
                "type", "GUEST", "flatId", w.flat101(), "purpose", "Dinner",
                "validFrom", now.minusSeconds(60).toString(), "validUntil", now.plus(Duration.ofHours(6)).toString()),
                w.resident101Token()).get("id").asString();
        if (enter) {
            sendOk("POST", "/api/v1/visitors/" + id + "/entry", null, w.guardToken());
        }
        return id;
    }

    private String courierInside() throws Exception {
        String id = sendOk("POST", "/api/v1/deliveries", Map.of("category", "COURIER", "company", "ParcelGo",
                "agentName", "Sanjay", "flatId", world.flat101()), world.guardToken()).get("id").asString();
        sendOk("POST", "/api/v1/deliveries/" + id + "/entry", null, world.guardToken());
        return id;
    }

    private String staffInside(String mobile, String passNumber) throws Exception {
        String id = sendOk("POST", "/api/v1/domestic-staff", Map.of("name", "Sunita Devi", "mobile", mobile,
                "category", "MAID", "flatIds", List.of(world.flat101()), "passNumber", passNumber), world.adminToken())
                .get("id").asString();
        sendOk("POST", "/api/v1/domestic-staff/" + id + "/check-in", null, world.guardToken());
        return id;
    }

    private static Map<String, Object> action(String clientId, String type, String targetId, Instant at) {
        return Map.of("clientActionId", clientId, "type", type, "targetId", targetId, "occurredAt", at.toString());
    }

    private JsonNode sync(String token, List<Map<String, Object>> actions) throws Exception {
        return sendOk("POST", SYNC, Map.of("actions", actions), token).get("results");
    }

    @Test
    void exitsRecordedOfflineAreAppliedAtTheirTimeAndOnlyOnce() throws Exception {
        String visitor = visitorInside(world, "9811100001", true);
        String courier = courierInside();
        String maid = staffInside("9123456781", "GR-S-2001");

        // The gate phone lost the network; the three left 25 minutes before it came back 15 minutes later.
        clock.advance(Duration.ofMinutes(40));
        Instant left = clock.instant().minus(Duration.ofMinutes(25)).truncatedTo(ChronoUnit.MILLIS);
        String guard = accessToken(world.guardMobile());
        List<Map<String, Object>> batch = List.of(
                action("visitor-exit-0001", "VISITOR_EXIT", visitor, left),
                action("courier-exit-0001", "DELIVERY_EXIT", courier, left.plusSeconds(60)),
                action("maid-exit-00000001", "STAFF_EXIT", maid, left.plusSeconds(120)));
        JsonNode results = sync(guard, batch);
        for (int i = 0; i < 3; i++) {
            assertThat(results.get(i).get("clientActionId").asString()).isEqualTo(batch.get(i).get("clientActionId"));
            assertThat(results.get(i).get("outcome").asString()).isEqualTo("APPLIED");
            assertThat(results.get(i).get("duplicate").asBoolean()).isFalse();
            assertThat(Instant.parse(results.get(i).get("appliedAt").asString()))
                    .isEqualTo(Instant.parse((String) batch.get(i).get("occurredAt")));
        }

        // Applied at the time it happened, and the timeline says it was recorded offline.
        JsonNode v = sendOk("GET", "/api/v1/visitors/" + visitor, null, guard);
        assertThat(v.get("status").asString()).isEqualTo("CHECKED_OUT");
        assertThat(Instant.parse(v.get("exitAt").asString())).isEqualTo(left);
        JsonNode lastEvent = v.get("history").get(v.get("history").size() - 1);
        assertThat(lastEvent.get("title").asString()).isEqualTo("Exited the premises");
        assertThat(lastEvent.get("description").asString()).isEqualTo("Recorded while the gate was offline");
        assertThat(Instant.parse(lastEvent.get("at").asString())).isEqualTo(left);
        assertThat(Instant.parse(sendOk("GET", "/api/v1/deliveries/" + courier, null, guard).get("exitAt").asString()))
                .isEqualTo(left.plusSeconds(60));
        JsonNode sunita = sendOk("GET", "/api/v1/domestic-staff/" + maid, null, world.adminToken());
        assertThat(sunita.get("inside").asBoolean()).isFalse();
        assertThat(Instant.parse(sunita.get("lastCheckOutAt").asString())).isEqualTo(left.plusSeconds(120));

        // The phone did not get the answer and sends the batch again: same results, nothing changes.
        JsonNode again = sync(guard, batch);
        for (int i = 0; i < 3; i++) {
            assertThat(again.get(i).get("outcome").asString()).isEqualTo("APPLIED");
            assertThat(again.get(i).get("duplicate").asBoolean()).isTrue();
            assertThat(again.get(i).get("appliedAt").asString()).isEqualTo(results.get(i).get("appliedAt").asString());
        }
        getWith(SYNC, world.adminToken()).andExpect(jsonPath("$.totalElements").value(3));
    }

    @Test
    void everyActionIsCheckedAgainAndRefusalsAreKeptForTheOffice() throws Exception {
        String neverEntered = visitorInside(world, "9811100002", false);
        String leftOnline = visitorInside(world, "9811100003", true);
        sendOk("POST", "/api/v1/visitors/" + leftOnline + "/exit", null, world.guardToken());
        String stale = visitorInside(world, "9811100004", true);
        String early = visitorInside(world, "9811100005", true);
        String courier = courierInside();
        World other = worlds().build("Other Offline Society");
        String foreign = visitorInside(other, "9811100006", true);

        // Off duty by the time the network is back: the exits happened during the shift, so they still count.
        sendOk("POST", "/api/v1/guards/me/duty", Map.of("onDuty", false), world.guardToken());
        // The office took delivery duties away from this guard in the meantime.
        sendOk("PUT", "/api/v1/guards/" + world.guardId(), Map.of("permissions", List.of("VISITOR_ENTRY", "STAFF_ATTENDANCE")),
                world.adminToken());
        Instant now = clock.instant();
        String guard = accessToken(world.guardMobile());
        JsonNode results = sync(guard, List.of(
                action("never-entered-01", "VISITOR_EXIT", neverEntered, now),
                action("left-online-0001", "VISITOR_EXIT", leftOnline, now),
                action("stale-exit-00001", "VISITOR_EXIT", stale, now.minus(Duration.ofHours(25))),
                action("clock-ahead-0001", "VISITOR_EXIT", early, now.plus(Duration.ofHours(1))),
                action("no-permission-01", "DELIVERY_EXIT", courier, now),
                action("other-society-01", "VISITOR_EXIT", foreign, now),
                action("unknown-target-1", "STAFF_EXIT", UUID.randomUUID().toString(), now),
                action("never-entered-01", "VISITOR_EXIT", neverEntered, now)));

        record Expected(String outcome, String code) {
        }
        List<Expected> expected = List.of(
                new Expected("REJECTED", "VISITOR_NOT_INSIDE"),
                new Expected("ALREADY_DONE", null),
                new Expected("REJECTED", "OFFLINE_ACTION_TOO_OLD"),
                new Expected("APPLIED", null),
                new Expected("REJECTED", "GUARD_PERMISSION_DENIED"),
                new Expected("REJECTED", "VISITOR_NOT_FOUND"),
                new Expected("REJECTED", "STAFF_NOT_FOUND"),
                new Expected("REJECTED", "VISITOR_NOT_INSIDE"));
        List<String> actual = new ArrayList<>();
        results.forEach(r -> actual.add(r.get("outcome").asString() + "/" + (r.get("code").isNull() ? null : r.get("code").asString())));
        assertThat(actual).containsExactlyElementsOf(expected.stream().map(e -> e.outcome() + "/" + e.code()).toList());
        assertThat(results.get(7).get("duplicate").asBoolean()).as("the same action twice in one batch").isTrue();
        assertThat(results.get(1).get("appliedAt").isNull()).isTrue();
        // A phone clock running ahead never records an exit in the future.
        assertThat(Instant.parse(results.get(3).get("appliedAt").asString())).isBeforeOrEqualTo(clock.instant());

        // Refusals change nothing: the courier and the other society's visitor are still inside.
        getWith("/api/v1/deliveries/" + courier, world.adminToken()).andExpect(jsonPath("$.exitAt").isEmpty());
        getWith("/api/v1/visitors/" + foreign, other.adminToken()).andExpect(jsonPath("$.status").value("CHECKED_IN"));
        getWith("/api/v1/visitors/" + stale, world.adminToken()).andExpect(jsonPath("$.status").value("CHECKED_IN"));

        // The office sees what happened offline, refusals included, and only for its own society.
        JsonNode refused = sendOk("GET", SYNC + "?outcome=REJECTED", null, world.adminToken());
        assertThat(refused.get("totalElements").asInt()).isEqualTo(5);
        JsonNode first = refused.get("content").get(0);
        assertThat(first.get("guardName").asString()).isNotBlank();
        assertThat(first.get("message").asString()).isNotBlank();
        getWith(SYNC, other.adminToken()).andExpect(jsonPath("$.totalElements").value(0));
        getWith(SYNC, world.resident101Token()).andExpect(status().isForbidden());
    }

    @Test
    void theSameActionSentTwiceAtOnceIsAppliedOnce() throws Exception {
        String visitor = visitorInside(world, "9811100008", true);
        Map<String, Object> exit = action("racing-exit-0001", "VISITOR_EXIT", visitor, clock.instant());
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<JsonNode> results = new ArrayList<>();
        try {
            List<Callable<JsonNode>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                calls.add(() -> sync(world.guardToken(), List.of(exit)).get(0));
            }
            for (Future<JsonNode> f : pool.invokeAll(calls)) {
                results.add(f.get());
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(results).allSatisfy(r -> assertThat(r.get("outcome").asString()).isEqualTo("APPLIED"));
        assertThat(results).filteredOn(r -> !r.get("duplicate").asBoolean()).hasSize(1);
        JsonNode history = sendOk("GET", "/api/v1/visitors/" + visitor, null, world.guardToken()).get("history");
        long exits = 0;
        for (JsonNode event : history) {
            if (event.get("title").asString().equals("Exited the premises")) {
                exits++;
            }
        }
        assertThat(exits).isEqualTo(1);
        getWith(SYNC, world.adminToken()).andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void onlyGuardsSendAndBatchesAreValidated() throws Exception {
        String visitor = visitorInside(world, "9811100007", true);
        Instant now = clock.instant();
        send("POST", SYNC, Map.of("actions", List.of(action("resident-try-001", "VISITOR_EXIT", visitor, now))),
                world.resident101Token()).andExpect(status().isForbidden());
        send("POST", SYNC, Map.of("actions", List.of(action("admin-try-00001", "VISITOR_EXIT", visitor, now))),
                world.adminToken()).andExpect(status().isForbidden());

        send("POST", SYNC, Map.of("actions", List.of()), world.guardToken()).andExpect(status().isBadRequest());
        send("POST", SYNC, Map.of("actions", List.of(action("x", "VISITOR_EXIT", visitor, now))), world.guardToken())
                .andExpect(status().isBadRequest());
        // Entries can never be sent later.
        Map<String, Object> entry = new HashMap<>(action("entry-try-00001", "VISITOR_EXIT", visitor, now));
        entry.put("type", "VISITOR_ENTRY");
        send("POST", SYNC, Map.of("actions", List.of(entry)), world.guardToken()).andExpect(status().isBadRequest());
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooMany.add(action("bulk-action-%04d".formatted(i), "VISITOR_EXIT", visitor, now));
        }
        send("POST", SYNC, Map.of("actions", tooMany), world.guardToken()).andExpect(status().isBadRequest());
        getWith("/api/v1/visitors/" + visitor, world.guardToken()).andExpect(jsonPath("$.status").value("CHECKED_IN"));
    }
}
