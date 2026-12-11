package com.mygateapp.visitors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.maintenance.MaintenanceJobs;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** V19: QR passes, one-time and multiple entries, validated by the server on every scan and entry. */
class VisitorPassIT extends IntegrationTest {

    @Autowired
    MutableClock clock;

    @Autowired
    MaintenanceJobs maintenance;

    World world;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Pass Society");
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private JsonNode pass(Map<String, Object> extra) throws Exception {
        Instant now = clock.instant();
        Map<String, Object> body = new HashMap<>(Map.of("name", "Meera Nair", "mobile", "9811122233", "type", "GUEST",
                "flatId", world.flat101(), "purpose", "Dinner",
                "validFrom", now.minusSeconds(60).toString(), "validUntil", now.plus(Duration.ofHours(6)).toString()));
        body.putAll(extra);
        return sendOk("POST", "/api/v1/visitor-invitations", body, world.resident101Token());
    }

    private org.springframework.test.web.servlet.ResultActions scan(String qrCode, String guardToken) throws Exception {
        return send("POST", "/api/v1/visitors/verify-pass", Map.of("qrCode", qrCode), guardToken);
    }

    @Test
    void aOneTimeQrPassLetsTheVisitorInOnceAndOnlyTheFlatSeesTheCode() throws Exception {
        JsonNode pass = pass(Map.of());
        String id = pass.get("id").asString();
        String qr = pass.get("qrCode").asString();
        assertThat(qr).startsWith("SGP1.").hasSize(50);
        assertThat(pass.get("entryMode").asString()).isEqualTo("SINGLE");
        assertThat(pass.get("entriesLeft").asInt()).isEqualTo(1);
        assertThat(pass.get("entriesUsed").asInt()).isZero();

        // The flat sees the QR code; the gate and the office never do.
        getWith("/api/v1/visitors/" + id, world.resident101Token()).andExpect(jsonPath("$.qrCode").value(qr));
        getWith("/api/v1/visitors/" + id, world.guardToken()).andExpect(jsonPath("$.qrCode").isEmpty());
        getWith("/api/v1/visitors/" + id, world.adminToken()).andExpect(jsonPath("$.qrCode").isEmpty());
        getWith("/api/v1/visitors?scope=EXPECTED", world.guardToken())
                .andExpect(jsonPath("$.content[0].qrCode").isEmpty());

        // A scan finds the pass without revealing its 6-digit code; it does not let anyone in by itself.
        scan(qr, world.guardToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.status").value("PRE_APPROVED"))
                .andExpect(jsonPath("$.passCode").value("******"));
        getWith("/api/v1/visitors/" + id, world.guardToken()).andExpect(jsonPath("$.movementStatus").value("NOT_ENTERED"));

        JsonNode entered = sendOk("POST", "/api/v1/visitors/" + id + "/entry", null, world.guardToken());
        assertThat(entered.get("status").asString()).isEqualTo("CHECKED_IN");
        assertThat(entered.get("entriesUsed").asInt()).isEqualTo(1);
        assertThat(entered.get("entriesLeft").asInt()).isZero();
        scan(qr, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITE_ALREADY_USED"));
        getWith("/api/v1/visitors/" + id, world.resident101Token()).andExpect(jsonPath("$.qrCode").isEmpty());
    }

    @Test
    void forgedTamperedForeignAndMalformedCodesAreRefused() throws Exception {
        String qr = pass(Map.of()).get("qrCode").asString();
        // Change a character in the middle of the signature (all 6 bits count there): it no longer matches.
        int middle = qr.length() - 10;
        String tampered = qr.substring(0, middle) + (qr.charAt(middle) == 'A' ? 'B' : 'A') + qr.substring(middle + 1);
        // The last character carries 2 bits of the signature and 4 unused bits: another spelling of the same
        // signature is refused too (one pass, one code).
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        int last = alphabet.indexOf(qr.charAt(qr.length() - 1));
        assertThat(last & 0b1111).as("canonical: unused bits are zero").isZero();
        String respelled = qr.substring(0, qr.length() - 1) + alphabet.charAt(last | 1);
        String[] parts = qr.split("\\.");
        for (String bad : List.of(tampered, respelled, "SGP1.AAAAAAAAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAA", "hello",
                "SGP1." + parts[1] + "." + parts[1], "SGP2." + parts[1] + "." + parts[2], qr + "x")) {
            scan(bad, world.guardToken())
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("INVITE_NOT_FOUND"))
                    .andExpect(jsonPath("$.message").value("This QR code is not a valid pass for this society."));
        }

        // A genuine pass of another society is not valid at this gate.
        World other = worlds().build("Other Pass Society");
        scan(qr, other.guardToken()).andExpect(status().isNotFound());

        // Exactly one of the code and the QR code.
        send("POST", "/api/v1/visitors/verify-pass", Map.of(), world.guardToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        send("POST", "/api/v1/visitors/verify-pass", Map.of("qrCode", qr, "passCode", "123456"), world.guardToken())
                .andExpect(status().isBadRequest());
        // Residents cannot scan.
        scan(qr, world.resident101Token()).andExpect(status().isForbidden());
    }

    @Test
    void aMultipleEntryPassAdmitsOneVisitAtATimeUntilItsEntriesAreUsed() throws Exception {
        JsonNode pass = pass(Map.of("entryMode", "MULTIPLE", "maxEntries", 2));
        String passId = pass.get("id").asString();
        String qr = pass.get("qrCode").asString();
        assertThat(pass.get("maxEntries").asInt()).isEqualTo(2);
        assertThat(pass.get("entriesLeft").asInt()).isEqualTo(2);

        scan(qr, world.guardToken()).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(passId));
        JsonNode first = sendOk("POST", "/api/v1/visitors/" + passId + "/entry", null, world.guardToken());
        String firstVisit = first.get("id").asString();
        assertThat(firstVisit).isNotEqualTo(passId);
        assertThat(first.get("passId").asString()).isEqualTo(passId);
        assertThat(first.get("status").asString()).isEqualTo("CHECKED_IN");
        assertThat(first.get("name").asString()).isEqualTo("Meera Nair");
        assertThat(first.get("passCode").isNull()).isTrue();
        getWith("/api/v1/visitors?scope=INSIDE", world.guardToken()).andExpect(jsonPath("$.content[0].id").value(firstVisit));

        // A copied code cannot let a second person in while the first is inside.
        scan(qr, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VISITOR_ALREADY_INSIDE"));
        send("POST", "/api/v1/visitors/" + passId + "/entry", null, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VISITOR_ALREADY_INSIDE"));

        sendOk("POST", "/api/v1/visitors/" + firstVisit + "/exit", null, world.guardToken());
        scan(qr, world.guardToken()).andExpect(status().isOk());
        String secondVisit = sendOk("POST", "/api/v1/visitors/" + passId + "/entry", null, world.guardToken()).get("id").asString();
        assertThat(secondVisit).isNotIn(passId, firstVisit);
        sendOk("POST", "/api/v1/visitors/" + secondVisit + "/exit", null, world.guardToken());

        scan(qr, world.guardToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITE_ENTRIES_USED"));
        JsonNode used = sendOk("GET", "/api/v1/visitors/" + passId, null, world.resident101Token());
        assertThat(used.get("entriesUsed").asInt()).isEqualTo(2);
        assertThat(used.get("entriesLeft").asInt()).isZero();
        assertThat(used.get("qrCode").isNull()).isTrue();
        assertThat(used.get("movementStatus").asString()).isEqualTo("NOT_ENTERED");
        assertThat(used.get("history").valueStream().filter(e -> e.get("title").asString().startsWith("Entry ")).count())
                .isEqualTo(2);
        getWith("/api/v1/visitors?scope=EXPECTED", world.resident101Token())
                .andExpect(jsonPath("$.content[?(@.id == '" + passId + "')]").isEmpty());
        // Both visits are in the flat's history and each told the residents.
        getWith("/api/v1/visitors?scope=HISTORY", world.resident101Token())
                .andExpect(jsonPath("$.content[?(@.id == '" + firstVisit + "')].status").value("CHECKED_OUT"));
        getWith("/api/v1/notifications", world.resident101Token())
                .andExpect(jsonPath("$.content[0].type").value("VISITOR_CHECKED_IN"))
                .andExpect(jsonPath("$.content[0].referenceId").value(secondVisit));
        // Visits cannot be cancelled; the 6-digit code of the pass behaves like its QR code.
        send("POST", "/api/v1/visitors/" + firstVisit + "/cancel", null, world.resident101Token())
                .andExpect(status().isConflict());
        send("POST", "/api/v1/visitors/verify-pass", Map.of("passCode", pass.get("passCode").asString()), world.guardToken())
                .andExpect(jsonPath("$.code").value("INVITE_ENTRIES_USED"));
    }

    @Test
    void revokingAPassInUseStopsTheNextEntryButTheVisitorCanLeave() throws Exception {
        JsonNode pass = pass(Map.of("entryMode", "MULTIPLE"));
        String passId = pass.get("id").asString();
        assertThat(pass.get("maxEntries").isNull()).isTrue();
        assertThat(pass.get("entriesLeft").isNull()).isTrue();
        String visit = sendOk("POST", "/api/v1/visitors/" + passId + "/entry", null, world.guardToken()).get("id").asString();

        // Another flat cannot revoke it.
        send("POST", "/api/v1/visitors/" + passId + "/cancel", null, world.resident102Token())
                .andExpect(status().isForbidden());
        JsonNode revoked = sendOk("POST", "/api/v1/visitors/" + passId + "/cancel", null, world.resident101Token());
        assertThat(revoked.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(revoked.get("qrCode").isNull()).isTrue();
        assertThat(revoked.get("history").valueStream().anyMatch(e -> "Pass revoked".equals(e.get("title").asString()))).isTrue();

        scan(pass.get("qrCode").asString(), world.guardToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITE_CANCELLED"));
        send("POST", "/api/v1/visitors/" + passId + "/entry", null, world.guardToken())
                .andExpect(jsonPath("$.code").value("INVITE_CANCELLED"));
        sendOk("POST", "/api/v1/visitors/" + visit + "/exit", null, world.guardToken());
    }

    @Test
    void concurrentEntriesWithOnePassAdmitOnePerson() throws Exception {
        String passId = pass(Map.of("entryMode", "MULTIPLE", "maxEntries", 10)).get("id").asString();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                calls.add(() -> send("POST", "/api/v1/visitors/" + passId + "/entry", null, world.guardToken())
                        .andReturn().getResponse().getStatus());
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : pool.invokeAll(calls)) {
                statuses.add(f.get());
            }
            assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
            assertThat(statuses).filteredOn(s -> s == 409).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
        JsonNode pass = sendOk("GET", "/api/v1/visitors/" + passId, null, world.resident101Token());
        assertThat(pass.get("entriesUsed").asInt()).isEqualTo(1);
    }

    @Test
    void passesAreOnlyValidInsideTheirWindow() throws Exception {
        Instant now = clock.instant();
        JsonNode pass = pass(Map.of("entryMode", "MULTIPLE", "validFrom", now.plus(Duration.ofHours(1)).toString(),
                "validUntil", now.plus(Duration.ofHours(3)).toString()));
        String passId = pass.get("id").asString();
        String qr = pass.get("qrCode").asString();
        scan(qr, world.guardToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITE_NOT_VALID_NOW"));
        send("POST", "/api/v1/visitors/" + passId + "/entry", null, world.guardToken())
                .andExpect(jsonPath("$.code").value("INVITE_NOT_VALID_NOW"));

        clock.advance(Duration.ofHours(4));
        String guard = accessToken(world.guardMobile());
        scan(qr, guard).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVITE_EXPIRED"));
        maintenance.expireVisitors();
        getWith("/api/v1/visitors/" + passId, accessToken(world.resident101Mobile()))
                .andExpect(jsonPath("$.status").value("EXPIRED"))
                .andExpect(jsonPath("$.qrCode").isEmpty());
        scan(qr, guard).andExpect(jsonPath("$.code").value("INVITE_EXPIRED"));
    }

    @Test
    void entryLimitsAreValidated() throws Exception {
        for (Map<String, Object> bad : List.<Map<String, Object>>of(
                Map.of("maxEntries", 3),
                Map.of("entryMode", "MULTIPLE", "maxEntries", 1),
                Map.of("entryMode", "MULTIPLE", "maxEntries", 101))) {
            Instant now = clock.instant();
            Map<String, Object> body = new HashMap<>(Map.of("name", "Meera Nair", "mobile", "9811122233", "type", "GUEST",
                    "flatId", world.flat101(), "purpose", "Dinner",
                    "validFrom", now.toString(), "validUntil", now.plus(Duration.ofHours(6)).toString()));
            body.putAll(bad);
            send("POST", "/api/v1/visitor-invitations", body, world.resident101Token())
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.errors[0].field").value("maxEntries"));
        }
    }
}
