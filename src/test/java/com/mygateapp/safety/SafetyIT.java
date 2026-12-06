package com.mygateapp.safety;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.safety.service.PassExpiryJob;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/** Gate passes, kid exit passes and emergency alerts: resident and guard flows as the Flutter app drives them. */
class SafetyIT extends IntegrationTest {

    @Autowired
    MutableClock clock;

    @Autowired
    PassExpiryJob expiryJob;

    World world;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Safety Society");
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private List<JsonNode> notifications(String token) throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/notifications?size=50", null, token);
        return StreamSupport.stream(page.get("content").spliterator(), false).toList();
    }

    private List<String> notificationTypes(String token) throws Exception {
        return notifications(token).stream().map(n -> n.get("type").asString()).toList();
    }

    // --------------------------------------------------------------- gate passes

    private Map<String, Object> gatePass(Instant from, Instant until) {
        Map<String, Object> body = new HashMap<>();
        body.put("flatId", world.flat101());
        body.put("purpose", "SHIFTING");
        body.put("items", List.of(Map.of("name", "Carton box", "quantity", 6), Map.of("name", "Study table", "quantity", 1)));
        body.put("carrier", Map.of("name", "Raju Movers", "mobile", "9890011223"));
        body.put("vehicleNumber", "MH12 KT 4410");
        body.put("validFrom", from.toString());
        body.put("validUntil", until.toString());
        return body;
    }

    @Test
    void gatePassIsVerifiedByCodeAndUsedOnce() throws Exception {
        Instant now = clock.instant();
        JsonNode pass = sendOk("POST", "/api/v1/gate-passes", gatePass(now, now.plus(Duration.ofHours(4))), world.resident101Token());
        String id = pass.get("id").asString();
        String code = pass.get("code").asString();
        assertThat(code).matches("\\d{6}");
        assertThat(pass.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(pass.get("items")).hasSize(2);
        assertThat(pass.get("carrier").get("name").asString()).isEqualTo("Raju Movers");
        assertThat(pass.get("vehicleNumber").asString()).isEqualTo("MH12KT4410");
        assertThat(pass.get("createdBy").get("name").asString()).isEqualTo("Aarav Mehta");
        assertThat(pass.get("history")).hasSize(1);

        JsonNode found = sendOk("GET", "/api/v1/gate-passes/verify?code=" + code, null, world.guardToken());
        assertThat(found.get("id").asString()).isEqualTo(id);
        assertThat(sendOk("GET", "/api/v1/gate-passes?scope=CURRENT", null, world.guardToken()).get("content")).hasSize(1);
        // Another flat's resident sees neither the list entry nor the pass.
        assertThat(sendOk("GET", "/api/v1/gate-passes", null, world.resident102Token()).get("content")).isEmpty();
        send("GET", "/api/v1/gate-passes/" + id, null, world.resident102Token()).andExpect(status().isForbidden());

        JsonNode exited = sendOk("POST", "/api/v1/gate-passes/" + id + "/allow-exit", null, world.guardToken());
        assertThat(exited.get("status").asString()).isEqualTo("EXITED");
        assertThat(exited.get("checkedBy").asString()).isEqualTo("Ramesh Yadav");
        assertThat(exited.get("gate").get("name").asString()).isEqualTo("Main Gate");
        assertThat(notificationTypes(world.resident101Token())).contains("GATE_PASS_UPDATE");

        send("POST", "/api/v1/gate-passes/" + id + "/allow-exit", null, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GATE_PASS_NOT_ACTIVE"));
        // The used code still resolves, so the guard sees why it fails.
        assertThat(sendOk("GET", "/api/v1/gate-passes/verify?code=" + code, null, world.guardToken())
                .get("status").asString()).isEqualTo("EXITED");
        assertThat(sendOk("GET", "/api/v1/gate-passes?scope=PAST", null, world.resident101Token()).get("content")).hasSize(1);
    }

    @Test
    void gatePassRulesRejectAndCancel() throws Exception {
        Instant now = clock.instant();
        send("POST", "/api/v1/gate-passes", gatePass(now, now.plus(Duration.ofHours(30))), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("validUntil"));
        send("GET", "/api/v1/gate-passes/verify?code=000000", null, world.guardToken())
                .andExpect(status().isNotFound());

        // Too early: from 30 minutes before validFrom.
        JsonNode later = sendOk("POST", "/api/v1/gate-passes",
                gatePass(now.plus(Duration.ofHours(2)), now.plus(Duration.ofHours(5))), world.resident101Token());
        send("POST", "/api/v1/gate-passes/" + later.get("id").asString() + "/allow-exit", null, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GATE_PASS_NOT_VALID_NOW"));

        send("POST", "/api/v1/gate-passes/" + later.get("id").asString() + "/reject", Map.of("reason", " "), world.guardToken())
                .andExpect(status().isBadRequest());
        JsonNode rejected = sendOk("POST", "/api/v1/gate-passes/" + later.get("id").asString() + "/reject",
                Map.of("reason", "Items do not match the list"), world.guardToken());
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(rejected.get("rejectionReason").asString()).isEqualTo("Items do not match the list");

        JsonNode toCancel = sendOk("POST", "/api/v1/gate-passes", gatePass(now, now.plus(Duration.ofHours(1))), world.resident101Token());
        assertThat(sendOk("POST", "/api/v1/gate-passes/" + toCancel.get("id").asString() + "/cancel", null,
                world.resident101Token()).get("status").asString()).isEqualTo("CANCELLED");
        send("POST", "/api/v1/gate-passes/" + toCancel.get("id").asString() + "/cancel", null, world.resident101Token())
                .andExpect(status().isConflict());
        // Residents cannot act as guards.
        send("POST", "/api/v1/gate-passes/" + toCancel.get("id").asString() + "/allow-exit", null, world.resident101Token())
                .andExpect(status().isForbidden());
    }

    @Test
    void unusedPassesExpire() throws Exception {
        Instant now = clock.instant();
        JsonNode pass = sendOk("POST", "/api/v1/gate-passes", gatePass(now, now.plus(Duration.ofHours(1))), world.resident101Token());
        clock.advance(Duration.ofHours(2));
        assertThat(expiryJob.expirePasses()).isGreaterThanOrEqualTo(1);
        assertThat(sendOk("GET", "/api/v1/gate-passes/" + pass.get("id").asString(), null, world.resident101Token())
                .get("status").asString()).isEqualTo("EXPIRED");
    }

    // ---------------------------------------------------------- kid exit passes

    private String addChild() throws Exception {
        Map<String, Object> child = new HashMap<>(Map.of("name", "Kabir Mehta", "relation", "SON", "minor", true,
                "appAccess", false));
        return sendOk("POST", "/api/v1/flats/" + world.flat101() + "/family-members", child, world.resident101Token())
                .get("id").asString();
    }

    @Test
    void kidPassExitAndReturnNotifyTheFlat() throws Exception {
        String childId = addChild();
        Instant now = clock.instant();
        JsonNode pass = sendOk("POST", "/api/v1/kid-exit-passes", Map.of("flatId", world.flat101(), "childMemberId", childId,
                "validFrom", now.toString(), "validUntil", now.plus(Duration.ofHours(3)).toString(),
                "companion", "Driver Ramu", "note", "Tuition"), world.resident101Token());
        String id = pass.get("id").asString();
        assertThat(pass.get("child").get("memberId").asString()).isEqualTo(childId);
        assertThat(pass.get("child").get("name").asString()).isEqualTo("Kabir Mehta");
        assertThat(pass.get("status").asString()).isEqualTo("ACTIVE");

        send("POST", "/api/v1/kid-exit-passes", Map.of("flatId", world.flat101(), "childMemberId", childId,
                "validFrom", now.plus(Duration.ofHours(1)).toString(), "validUntil", now.plus(Duration.ofHours(4)).toString()),
                world.resident101Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KID_PASS_OVERLAP"));
        send("POST", "/api/v1/kid-exit-passes/" + id + "/return", null, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KID_PASS_NOT_OUT"));

        JsonNode out = sendOk("POST", "/api/v1/kid-exit-passes/" + id + "/exit", null, world.guardToken());
        assertThat(out.get("status").asString()).isEqualTo("EXITED");
        assertThat(out.get("exitGate").get("name").asString()).isEqualTo("Main Gate");
        assertThat(out.get("exitRecordedBy").asString()).isEqualTo("Ramesh Yadav");
        send("POST", "/api/v1/kid-exit-passes/" + id + "/cancel", null, world.resident101Token())
                .andExpect(status().isConflict());
        assertThat(sendOk("GET", "/api/v1/kid-exit-passes?scope=CURRENT", null, world.guardToken()).get("content")).hasSize(1);

        JsonNode back = sendOk("POST", "/api/v1/kid-exit-passes/" + id + "/return", null, world.guardToken());
        assertThat(back.get("status").asString()).isEqualTo("RETURNED");
        assertThat(back.get("returnRecordedBy").asString()).isEqualTo("Ramesh Yadav");
        assertThat(back.get("history")).hasSize(3);
        assertThat(notificationTypes(world.resident101Token()).stream().filter("KID_EXIT_UPDATE"::equals).count()).isEqualTo(2);
        assertThat(sendOk("GET", "/api/v1/kid-exit-passes?scope=PAST", null, world.resident101Token()).get("content")).hasSize(1);
    }

    @Test
    void kidPassNeedsAMinorOfTheFlat() throws Exception {
        Map<String, Object> adult = new HashMap<>(Map.of("name", "Riya Mehta", "relation", "DAUGHTER", "minor", false,
                "appAccess", false));
        String adultId = sendOk("POST", "/api/v1/flats/" + world.flat101() + "/family-members", adult, world.resident101Token())
                .get("id").asString();
        Instant now = clock.instant();
        send("POST", "/api/v1/kid-exit-passes", Map.of("flatId", world.flat101(), "childMemberId", adultId,
                "validFrom", now.toString(), "validUntil", now.plus(Duration.ofHours(2)).toString()), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("childMemberId"));
        String childId = addChild();
        send("POST", "/api/v1/kid-exit-passes", Map.of("flatId", world.flat101(), "childMemberId", childId,
                "validFrom", now.toString(), "validUntil", now.plus(Duration.ofHours(13)).toString()), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("validUntil"));
        // Too early for the guard: the pass starts in 2 hours (15 minutes grace).
        JsonNode later = sendOk("POST", "/api/v1/kid-exit-passes", Map.of("flatId", world.flat101(), "childMemberId", childId,
                "validFrom", now.plus(Duration.ofHours(2)).toString(), "validUntil", now.plus(Duration.ofHours(4)).toString()),
                world.resident101Token());
        send("POST", "/api/v1/kid-exit-passes/" + later.get("id").asString() + "/exit", null, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KID_PASS_NOT_VALID_NOW"));
        assertThat(sendOk("POST", "/api/v1/kid-exit-passes/" + later.get("id").asString() + "/cancel", null,
                world.resident101Token()).get("status").asString()).isEqualTo("CANCELLED");
    }

    // ---------------------------------------------------------- emergency alerts

    private JsonNode raise(String token, String key) throws Exception {
        var request = post("/api/v1/emergency-alerts").contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("category", "MEDICAL", "flatId", world.flat101(), "note", "Mother feeling dizzy")))
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key);
        return body(mvc.perform(request).andExpect(status().isCreated()).andReturn());
    }

    @Test
    void sosReachesEveryGuardAndTheFamily() throws Exception {
        String spouseMobile = randomMobile();
        sendOk("POST", "/api/v1/flats/" + world.flat101() + "/family-members", Map.of("name", "Priya Mehta",
                "relation", "SPOUSE", "mobile", spouseMobile, "minor", false, "appAccess", true), world.resident101Token());
        // A second guard, off duty, must be alerted too.
        String offDutyMobile = randomMobile();
        sendOk("POST", "/api/v1/guards", Map.of("name", "Suresh Patil", "mobile", offDutyMobile, "gateId", world.gateId(),
                "shiftName", "Night shift", "shiftStart", "20:00", "shiftEnd", "08:00"), world.adminToken());
        String offDutyToken = accessToken(offDutyMobile);
        String spouseToken = accessToken(spouseMobile);

        String key = "sos-" + java.util.UUID.randomUUID();
        JsonNode alert = raise(world.resident101Token(), key);
        String id = alert.get("id").asString();
        assertThat(alert.get("status").asString()).isEqualTo("RAISED");
        assertThat(alert.get("raisedBy").get("mobile").asString()).isEqualTo(world.resident101Mobile());
        assertThat(alert.get("notifiedFamily").toString()).contains("Priya Mehta");
        // A retried request with the same key replays the first response instead of paging security twice.
        assertThat(raise(world.resident101Token(), key).get("id").asString()).isEqualTo(id);
        send("POST", "/api/v1/emergency-alerts", Map.of("category", "FIRE", "flatId", world.flat101()), world.resident101Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALERT_ALREADY_OPEN"));

        assertThat(notificationTypes(world.guardToken())).contains("EMERGENCY_ALERT");
        assertThat(notificationTypes(offDutyToken)).contains("EMERGENCY_ALERT");
        assertThat(notificationTypes(spouseToken)).contains("EMERGENCY_ALERT");
        assertThat(notificationTypes(world.resident101Token())).doesNotContain("EMERGENCY_ALERT");
        assertThat(notifications(world.guardToken()).getFirst().get("referenceId").asString()).isEqualTo(id);

        assertThat(sendOk("GET", "/api/v1/emergency-alerts?active=true", null, world.guardToken()).get("content")).hasSize(1);
        assertThat(sendOk("GET", "/api/v1/emergency-alerts", null, world.resident102Token()).get("content")).isEmpty();
        send("GET", "/api/v1/emergency-alerts/" + id, null, world.resident102Token()).andExpect(status().isForbidden());

        JsonNode acknowledged = sendOk("POST", "/api/v1/emergency-alerts/" + id + "/acknowledge", null, world.guardToken());
        assertThat(acknowledged.get("status").asString()).isEqualTo("ACKNOWLEDGED");
        assertThat(acknowledged.get("acknowledgedBy").get("name").asString()).isEqualTo("Ramesh Yadav");
        send("POST", "/api/v1/emergency-alerts/" + id + "/acknowledge", null, offDutyToken)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALERT_ALREADY_TAKEN"));

        assertThat(sendOk("POST", "/api/v1/emergency-alerts/" + id + "/respond", null, world.guardToken())
                .get("status").asString()).isEqualTo("RESPONDING");
        JsonNode resolved = sendOk("POST", "/api/v1/emergency-alerts/" + id + "/resolve", Map.of("note", "Ambulance called"),
                world.guardToken());
        assertThat(resolved.get("status").asString()).isEqualTo("RESOLVED");
        assertThat(resolved.get("closingNote").asString()).isEqualTo("Ambulance called");
        assertThat(resolved.get("history")).hasSize(4);
        assertThat(notificationTypes(world.resident101Token()).stream().filter("EMERGENCY_ALERT_UPDATE"::equals).count())
                .isEqualTo(3);
        assertThat(sendOk("GET", "/api/v1/emergency-alerts?active=true", null, world.guardToken()).get("content")).isEmpty();

        // Closed: a new SOS can be raised again.
        raise(world.resident101Token(), "sos-" + java.util.UUID.randomUUID());
    }

    @Test
    void residentCancelsAndGuardsStandDown() throws Exception {
        JsonNode alert = raise(world.resident101Token(), "sos-" + java.util.UUID.randomUUID());
        String id = alert.get("id").asString();
        // Respond straight from RAISED acknowledges first.
        JsonNode responding = sendOk("POST", "/api/v1/emergency-alerts/" + id + "/respond", null, world.guardToken());
        assertThat(responding.get("acknowledgedBy").isNull()).isFalse();

        send("POST", "/api/v1/emergency-alerts/" + id + "/cancel", Map.of("reason", "False alarm"), world.resident102Token())
                .andExpect(status().isForbidden());
        JsonNode cancelled = sendOk("POST", "/api/v1/emergency-alerts/" + id + "/cancel", Map.of("reason", "False alarm"),
                world.resident101Token());
        assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(notificationTypes(world.guardToken())).contains("EMERGENCY_ALERT_UPDATE");
        send("POST", "/api/v1/emergency-alerts/" + id + "/resolve", null, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALERT_CLOSED"));
        // Guards cannot raise, residents cannot respond.
        send("POST", "/api/v1/emergency-alerts", Map.of("category", "FIRE", "flatId", world.flat101()), world.guardToken())
                .andExpect(status().isForbidden());
        send("POST", "/api/v1/emergency-alerts/" + id + "/acknowledge", null, world.resident101Token())
                .andExpect(status().isForbidden());
    }

    // ---------------------------------------------------------------- the office

    @Test
    void officeAcknowledgesAndResolvesAnSos() throws Exception {
        String id = raise(world.resident101Token(), "sos-" + java.util.UUID.randomUUID()).get("id").asString();
        // The office is told at once, like the guards.
        assertThat(notificationTypes(world.adminToken())).contains("EMERGENCY_ALERT");
        // The society admin sees every alert of the society.
        assertThat(sendOk("GET", "/api/v1/emergency-alerts?active=true", null, world.adminToken()).get("content")).hasSize(1);
        assertThat(sendOk("GET", "/api/v1/emergency-alerts/" + id, null, world.adminToken()).get("status").asString())
                .isEqualTo("RAISED");

        JsonNode acknowledged = sendOk("POST", "/api/v1/emergency-alerts/" + id + "/acknowledge", null, world.adminToken());
        assertThat(acknowledged.get("status").asString()).isEqualTo("ACKNOWLEDGED");
        assertThat(acknowledged.get("acknowledgedBy").isNull()).isFalse();
        assertThat(acknowledged.get("history").toString()).contains("Acknowledged by the society office");
        // Someone already has it: a guard cannot take it again, but can still go.
        send("POST", "/api/v1/emergency-alerts/" + id + "/acknowledge", null, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALERT_ALREADY_TAKEN"));
        send("POST", "/api/v1/emergency-alerts/" + id + "/acknowledge", null, world.adminToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALERT_ALREADY_TAKEN"));

        // The office was not on site: it has to say how the alert was resolved.
        send("POST", "/api/v1/emergency-alerts/" + id + "/resolve", Map.of("note", "  "), world.adminToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("note"));
        JsonNode resolved = sendOk("POST", "/api/v1/emergency-alerts/" + id + "/resolve",
                Map.of("note", "Doctor from B-402 attended"), world.adminToken());
        assertThat(resolved.get("status").asString()).isEqualTo("RESOLVED");
        assertThat(resolved.get("closingNote").asString()).isEqualTo("Doctor from B-402 attended");
        assertThat(notificationTypes(world.resident101Token())).contains("EMERGENCY_ALERT_UPDATE");
        // Guards are told to stand down.
        assertThat(notificationTypes(world.guardToken())).contains("EMERGENCY_ALERT_UPDATE");
        send("POST", "/api/v1/emergency-alerts/" + id + "/resolve", Map.of("note", "Again"), world.adminToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALERT_CLOSED"));

        JsonNode audit = sendOk("GET", "/api/v1/audit-logs", null, world.adminToken());
        assertThat(audit.toString()).contains("EMERGENCY_ALERT_ACKNOWLEDGED", "EMERGENCY_ALERT_RESOLVED");
        // Residents still cannot act on alerts, and other flats cannot read them.
        send("POST", "/api/v1/emergency-alerts/" + id + "/resolve", Map.of("note", "x"), world.resident101Token())
                .andExpect(status().isForbidden());
        send("GET", "/api/v1/emergency-alerts/" + id, null, world.resident102Token()).andExpect(status().isForbidden());
    }

    @Test
    void officeReadsTheGatePassAndKidPassLog() throws Exception {
        Instant now = clock.instant();
        String passId = sendOk("POST", "/api/v1/gate-passes", gatePass(now, now.plus(Duration.ofHours(4))),
                world.resident101Token()).get("id").asString();
        String childId = addChild();
        sendOk("POST", "/api/v1/kid-exit-passes", Map.of("flatId", world.flat101(), "childMemberId", childId,
                "validFrom", now.toString(), "validUntil", now.plus(Duration.ofHours(2)).toString()), world.resident101Token());

        assertThat(sendOk("GET", "/api/v1/gate-passes?scope=CURRENT", null, world.adminToken()).get("content")).hasSize(1);
        JsonNode pass = sendOk("GET", "/api/v1/gate-passes/" + passId, null, world.adminToken());
        assertThat(pass.get("code").asString()).matches("\\d{6}");
        assertThat(pass.get("history")).isNotEmpty();
        assertThat(sendOk("GET", "/api/v1/kid-exit-passes", null, world.adminToken()).get("content")).hasSize(1);
        // Read-only: the office cannot use the guard actions or create passes.
        send("POST", "/api/v1/gate-passes/" + passId + "/allow-exit", null, world.adminToken())
                .andExpect(status().isForbidden());
        send("POST", "/api/v1/gate-passes", gatePass(now, now.plus(Duration.ofHours(4))), world.adminToken())
                .andExpect(status().isForbidden());
        // Another flat's resident still sees only their own.
        assertThat(sendOk("GET", "/api/v1/gate-passes", null, world.resident102Token()).get("content")).isEmpty();
    }
}
