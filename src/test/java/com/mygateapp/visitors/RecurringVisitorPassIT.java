package com.mygateapp.visitors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/** V20: recurring invitations, a multiple-entry pass that works on chosen days in a daily window (society time). */
class RecurringVisitorPassIT extends IntegrationTest {

    private static final ZoneId SOCIETY_ZONE = ZoneId.of("Asia/Kolkata");

    @Autowired
    MutableClock clock;

    World world;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Recurring Society");
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    /** Moves the clock forward to the next {@code day} at {@code time}, society time (at least a day ahead). */
    private void moveTo(DayOfWeek day, LocalTime time) {
        ZonedDateTime now = clock.instant().atZone(SOCIETY_ZONE);
        ZonedDateTime target = now.plusDays(1).with(TemporalAdjusters.nextOrSame(day)).with(time);
        clock.advance(Duration.between(now, target));
    }

    private void advance(Duration duration) {
        clock.advance(duration);
    }

    private Map<String, Object> request(Map<String, Object> extra) {
        Instant now = clock.instant();
        Map<String, Object> body = new HashMap<>(Map.of("name", "Ravi Tutor", "mobile", "9811122244", "type", "GUEST",
                "flatId", world.flat101(), "purpose", "Maths tuition",
                "validFrom", now.minusSeconds(60).toString(), "validUntil", now.plus(Duration.ofDays(14)).toString()));
        body.putAll(extra);
        return body;
    }

    private static Map<String, Object> schedule(List<String> days, String start, String end) {
        return Map.of("recurrenceDays", days, "dailyStart", start, "dailyEnd", end);
    }

    private ResultActions scan(String qrCode) throws Exception {
        return send("POST", "/api/v1/visitors/verify-pass", Map.of("qrCode", qrCode), accessToken(world.guardMobile()));
    }

    private List<String> expectedAtGate() throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/visitors?scope=EXPECTED&size=50", null, accessToken(world.guardMobile()));
        List<String> ids = new ArrayList<>();
        page.get("content").forEach(v -> ids.add(v.get("id").asString()));
        return ids;
    }

    private long expectedOnDashboard() throws Exception {
        return sendOk("GET", "/api/v1/guards/dashboard", null, accessToken(world.guardMobile())).get("approvedWaitingCount").asLong();
    }

    @Test
    void aRecurringPassLetsTheVisitorInOnlyOnItsDaysAndHours() throws Exception {
        moveTo(DayOfWeek.MONDAY, LocalTime.of(9, 0));
        String resident = accessToken(world.resident101Mobile());
        JsonNode pass = sendOk("POST", "/api/v1/visitor-invitations",
                request(schedule(List.of("WEDNESDAY", "MONDAY"), "10:00", "12:00")), resident);
        String passId = pass.get("id").asString();
        String qr = pass.get("qrCode").asString();
        assertThat(pass.get("entryMode").asString()).as("recurring means several entries").isEqualTo("MULTIPLE");
        assertThat(pass.get("recurrenceDays").toString()).isEqualTo("[\"MONDAY\",\"WEDNESDAY\"]");
        assertThat(pass.get("dailyStart").asString()).startsWith("10:00");
        assertThat(pass.get("dailyEnd").asString()).startsWith("12:00");
        assertThat(pass.get("history").get(0).get("description").asString())
                .isEqualTo("Recurring pass: Mon, Wed, 10:00 AM to 12:00 PM");

        // Monday 9:00, before the daily window: expected today, but not valid yet.
        assertThat(expectedAtGate()).contains(passId);
        assertThat(expectedOnDashboard()).isEqualTo(1);
        scan(qr).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITE_NOT_VALID_NOW"))
                .andExpect(jsonPath("$.message").value("This pass is only valid Mon, Wed, 10:00 AM to 12:00 PM."));
        send("POST", "/api/v1/visitors/" + passId + "/entry", null, accessToken(world.guardMobile()))
                .andExpect(jsonPath("$.code").value("INVITE_NOT_VALID_NOW"));

        // Monday 10:00: in.
        advance(Duration.ofHours(1));
        scan(qr).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(passId));
        JsonNode visit = sendOk("POST", "/api/v1/visitors/" + passId + "/entry", null, accessToken(world.guardMobile()));
        assertThat(visit.get("passId").asString()).isEqualTo(passId);
        sendOk("POST", "/api/v1/visitors/" + visit.get("id").asString() + "/exit", null, accessToken(world.guardMobile()));

        // Monday 12:30, after the window; Tuesday 10:30, not one of its days: not valid, not expected at the gate.
        advance(Duration.ofMinutes(150));
        scan(qr).andExpect(jsonPath("$.code").value("INVITE_NOT_VALID_NOW"));
        assertThat(expectedAtGate()).doesNotContain(passId);
        advance(Duration.ofHours(22));
        scan(qr).andExpect(jsonPath("$.code").value("INVITE_NOT_VALID_NOW"));
        assertThat(expectedAtGate()).doesNotContain(passId);
        assertThat(expectedOnDashboard()).isZero();
        // The flat still sees its pass with the QR code.
        getWith("/api/v1/visitors/" + passId, accessToken(world.resident101Mobile()))
                .andExpect(jsonPath("$.status").value("PRE_APPROVED"))
                .andExpect(jsonPath("$.qrCode").value(qr))
                .andExpect(jsonPath("$.entriesUsed").value(1));

        // Wednesday 11:59: in again (the window includes its last minute).
        advance(Duration.ofDays(1).plusMinutes(89));
        assertThat(expectedAtGate()).contains(passId);
        assertThat(expectedOnDashboard()).isEqualTo(1);
        scan(qr).andExpect(status().isOk());
        sendOk("POST", "/api/v1/visitors/" + passId + "/entry", null, accessToken(world.guardMobile()));

        // Revoking stops the remaining days.
        sendOk("POST", "/api/v1/visitors/" + passId + "/cancel", null, accessToken(world.resident101Mobile()));
        advance(Duration.ofDays(5));
        scan(qr).andExpect(jsonPath("$.code").value("INVITE_CANCELLED"));
    }

    @Test
    void recurringPassesCanCoverWeeksButAreValidated() throws Exception {
        moveTo(DayOfWeek.MONDAY, LocalTime.of(8, 0));
        String resident = accessToken(world.resident101Mobile());
        Instant now = clock.instant();

        // Longer than a one-off invite may be (7 days by default), up to 90 days.
        JsonNode term = sendOk("POST", "/api/v1/visitor-invitations", request(Map.of(
                "recurrenceDays", List.of("TUESDAY", "THURSDAY"), "dailyStart", "16:00", "dailyEnd", "18:00",
                "maxEntries", 20, "validUntil", now.plus(Duration.ofDays(60)).toString())), resident);
        assertThat(term.get("maxEntries").asInt()).isEqualTo(20);
        assertThat(term.get("entriesLeft").asInt()).isEqualTo(20);

        record Bad(Map<String, Object> body, String field) {
        }
        List<Bad> bad = List.of(
                new Bad(Map.of("recurrenceDays", List.of("MONDAY"), "dailyStart", "10:00", "dailyEnd", "12:00",
                        "entryMode", "SINGLE"), "entryMode"),
                new Bad(Map.of("recurrenceDays", List.of("MONDAY"), "dailyEnd", "12:00"), "dailyStart"),
                new Bad(Map.of("recurrenceDays", List.of("MONDAY"), "dailyStart", "10:00"), "dailyEnd"),
                new Bad(schedule(List.of("MONDAY"), "12:00", "12:00"), "dailyEnd"),
                new Bad(schedule(List.of("MONDAY"), "12:00", "10:00"), "dailyEnd"),
                new Bad(Map.of("dailyStart", "10:00", "dailyEnd", "12:00"), "recurrenceDays"),
                new Bad(Map.of("recurrenceDays", List.of("MONDAY"), "dailyStart", "10:00", "dailyEnd", "12:00",
                        "validUntil", now.plus(Duration.ofDays(91)).toString()), "validUntil"),
                // Monday 8:00 to Saturday 8:00 has no Sunday.
                new Bad(Map.of("recurrenceDays", List.of("SUNDAY"), "dailyStart", "10:00", "dailyEnd", "12:00",
                        "validUntil", now.plus(Duration.ofDays(5)).toString()), "recurrenceDays"),
                // Today's window is over (Monday 7:00-7:30 at 8:00) and the pass ends tonight.
                new Bad(Map.of("recurrenceDays", List.of("MONDAY"), "dailyStart", "07:00", "dailyEnd", "07:30",
                        "validUntil", now.plus(Duration.ofHours(12)).toString()), "recurrenceDays"));
        for (Bad b : bad) {
            send("POST", "/api/v1/visitor-invitations", request(b.body()), resident)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].field").value(b.field()));
        }
        // An unknown day is refused as a bad request too.
        send("POST", "/api/v1/visitor-invitations", request(schedule(List.of("FUNDAY"), "10:00", "12:00")), resident)
                .andExpect(status().isBadRequest());
    }
}
