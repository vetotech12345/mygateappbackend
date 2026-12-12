package com.mygateapp.parcels;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.parcels.dto.ParcelDtos;
import com.mygateapp.parcels.service.ParcelService;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * Parcel handover (Part 2 §22, V26): parcels kept at the security desk, the flat's collection code, its wrong tries,
 * the handover and return by the guard, parcels from "leave at gate", the locker interface and retention.
 */
class ParcelIT extends IntegrationTest {

    @Autowired
    ParcelService parcelService;

    World w;

    @BeforeEach
    void setUp() throws Exception {
        w = worlds().build("Parcel Society");
    }

    private JsonNode receive(World world, String courier, String description) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("flatId", world.flat101(), "courier", courier, "packageCount", 2));
        if (description != null) {
            body.put("description", description);
        }
        return sendOk("POST", "/api/v1/parcels", body, world.guardToken());
    }

    private String codeOf(String id, String residentToken) throws Exception {
        String code = sendOk("GET", "/api/v1/parcels/" + id, null, residentToken).get("collectionCode").asString();
        assertThat(code).matches("\\d{6}");
        return code;
    }

    private static String wrong(String code) {
        return String.format("%06d", (Integer.parseInt(code) + 1) % 1_000_000);
    }

    private org.springframework.test.web.servlet.ResultActions handOver(String id, String code, String token)
            throws Exception {
        return send("POST", "/api/v1/parcels/" + id + "/handover", Map.of("code", code), token);
    }

    private List<JsonNode> notifications(String token) throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/notifications?size=50", null, token);
        return StreamSupport.stream(page.get("content").spliterator(), false).toList();
    }

    private static List<String> titles(JsonNode parcel) {
        return StreamSupport.stream(parcel.get("history").spliterator(), false).map(e -> e.get("title").asString())
                .toList();
    }

    // ------------------------------------------------------------------ the main flow

    @Test
    void aParcelLoggedAtTheDeskIsCollectedWithTheFlatsCode() throws Exception {
        JsonNode parcel = receive(w, "Amazon", "Large box");
        String id = parcel.get("id").asString();
        assertThat(parcel.get("status").asString()).isEqualTo("RECEIVED");
        assertThat(parcel.get("storage").asString()).isEqualTo("DESK");
        assertThat(parcel.get("gate").get("name").asString()).isEqualTo("Main Gate");
        assertThat(parcel.get("receivedBy").asString()).isEqualTo("Ramesh Yadav");
        assertThat(parcel.get("packageCount").asInt()).isEqualTo(2);
        assertThat(parcel.get("collectionCode").isNull()).as("the guard never gets the code").isTrue();
        assertThat(titles(parcel)).containsExactly("Received at Main Gate");

        // The flat sees it with its code, in the list and the detail; the push does not carry the code.
        String code = codeOf(id, w.resident101Token());
        JsonNode mine = sendOk("GET", "/api/v1/parcels", null, w.resident101Token());
        assertThat(mine.get("totalElements").asInt()).isOne();
        assertThat(mine.get("content").get(0).get("collectionCode").asString()).isEqualTo(code);
        JsonNode told = notifications(w.resident101Token()).getFirst();
        assertThat(told.get("type").asString()).isEqualTo("PARCEL_UPDATE");
        assertThat(told.get("title").asString()).isEqualTo("Parcel from Amazon is at the Main Gate");
        assertThat(told.get("referenceType").asString()).isEqualTo("PARCEL");
        assertThat(told.get("referenceId").asString()).isEqualTo(id);
        assertThat(told.get("title").asString() + told.get("body").asString()).doesNotContain(code);

        // The office reads the log without codes; another flat sees nothing.
        JsonNode office = sendOk("GET", "/api/v1/parcels", null, w.adminToken());
        assertThat(office.get("content").get(0).get("collectionCode").isNull()).isTrue();
        assertThat(sendOk("GET", "/api/v1/parcels/" + id, null, w.adminToken()).get("collectionCode").isNull()).isTrue();
        assertThat(sendOk("GET", "/api/v1/parcels", null, w.resident102Token()).get("totalElements").asInt()).isZero();
        send("GET", "/api/v1/parcels/" + id, null, w.resident102Token()).andExpect(status().isForbidden());

        JsonNode done = sendOk("POST", "/api/v1/parcels/" + id + "/handover",
                Map.of("code", code, "collectedBy", "Priya (daughter)"), w.guardToken());
        assertThat(done.get("status").asString()).isEqualTo("COLLECTED");
        assertThat(done.get("closedBy").asString()).isEqualTo("Ramesh Yadav");
        assertThat(done.get("closedGate").get("name").asString()).isEqualTo("Main Gate");
        assertThat(done.get("collectedBy").asString()).isEqualTo("Priya (daughter)");
        assertThat(done.get("closedAt").isNull()).isFalse();
        assertThat(titles(done)).containsExactly("Received at Main Gate", "Collected at Main Gate");

        JsonNode collected = notifications(w.resident101Token()).getFirst();
        assertThat(collected.get("title").asString()).isEqualTo("Parcel from Amazon collected");
        assertThat(collected.get("body").asString())
                .isEqualTo("Handed over to Priya (daughter) at Main Gate by Ramesh Yadav.");
        JsonNode after = sendOk("GET", "/api/v1/parcels/" + id, null, w.resident101Token());
        assertThat(after.get("collectionCode").isNull()).as("a used code is not shown again").isTrue();
        assertThat(sendOk("GET", "/api/v1/parcels", null, w.resident101Token()).get("totalElements").asInt()).isZero();
        assertThat(sendOk("GET", "/api/v1/parcels?scope=HISTORY", null, w.resident101Token()).get("content").get(0)
                .get("id").asString()).isEqualTo(id);

        handOver(id, code, w.guardToken()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PARCEL_CLOSED"));
    }

    @Test
    void wrongCodesAreCountedAndBlockTheCodeUntilTheFlatGetsANewOne() throws Exception {
        String id = receive(w, "Flipkart", null).get("id").asString();
        String code = codeOf(id, w.resident101Token());

        // A code that is not 6 digits is a typing mistake, not a try.
        handOver(id, "12345", w.guardToken()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        for (int left = 4; left >= 1; left--) {
            handOver(id, wrong(code), w.guardToken()).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("PARCEL_CODE_WRONG"))
                    .andExpect(jsonPath("$.errors[0].field").value("code"))
                    .andExpect(jsonPath("$.message").value(left == 1 ? "Wrong code. 1 try left."
                            : "Wrong code. " + left + " tries left."));
        }
        handOver(id, wrong(code), w.guardToken()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARCEL_CODE_WRONG"));
        handOver(id, code, w.guardToken()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PARCEL_CODE_BLOCKED"));

        // The tries were kept although each request failed; the flat is told and sees no usable code.
        JsonNode blocked = sendOk("GET", "/api/v1/parcels/" + id, null, w.resident101Token());
        assertThat(blocked.get("codeBlocked").asBoolean()).isTrue();
        assertThat(blocked.get("collectionCode").isNull()).isTrue();
        assertThat(titles(blocked).stream().filter(t -> t.equals("Wrong collection code entered at Main Gate")))
                .hasSize(5);
        assertThat(notifications(w.resident101Token()).getFirst().get("title").asString())
                .isEqualTo("Collection code blocked: parcel from Flipkart");

        // Only the flat's residents can ask for a new code.
        send("POST", "/api/v1/parcels/" + id + "/new-code", null, w.resident102Token())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_FLAT_RESIDENT"));
        send("POST", "/api/v1/parcels/" + id + "/new-code", null, w.guardToken()).andExpect(status().isForbidden());
        JsonNode fresh = sendOk("POST", "/api/v1/parcels/" + id + "/new-code", null, w.resident101Token());
        assertThat(fresh.get("codeBlocked").asBoolean()).isFalse();
        String newCode = fresh.get("collectionCode").asString();
        assertThat(newCode).matches("\\d{6}").isNotEqualTo(code);

        handOver(id, code, w.guardToken()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Wrong code. 4 tries left."));
        assertThat(sendOk("POST", "/api/v1/parcels/" + id + "/handover", Map.of("code", newCode), w.guardToken())
                .get("status").asString()).isEqualTo("COLLECTED");
        send("POST", "/api/v1/parcels/" + id + "/new-code", null, w.resident101Token())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PARCEL_CLOSED"));
    }

    @Test
    void aDeliveryLeftAtTheGateIsKeptAsAParcel() throws Exception {
        String delivery = sendOk("POST", "/api/v1/deliveries", Map.of("category", "GROCERY", "company", "FreshCart",
                "agentName", "Imran", "flatId", w.flat101(), "packageCount", 3), w.guardToken()).get("id").asString();
        sendOk("POST", "/api/v1/deliveries/" + delivery + "/leave-at-gate", null, w.resident101Token());

        JsonNode list = sendOk("GET", "/api/v1/parcels", null, w.resident101Token());
        assertThat(list.get("totalElements").asInt()).isOne();
        JsonNode parcel = sendOk("GET", "/api/v1/parcels/" + list.get("content").get(0).get("id").asString(), null,
                w.resident101Token());
        assertThat(parcel.get("courier").asString()).isEqualTo("FreshCart");
        assertThat(parcel.get("packageCount").asInt()).isEqualTo(3);
        assertThat(parcel.get("deliveryId").asString()).isEqualTo(delivery);
        assertThat(parcel.get("receivedBy").asString()).isEqualTo("Ramesh Yadav");
        assertThat(parcel.get("collectionCode").asString()).matches("\\d{6}");
        JsonNode kept = parcel.get("history").get(0);
        assertThat(kept.get("title").asString()).isEqualTo("Kept at Main Gate");
        assertThat(kept.get("description").asString()).isEqualTo("The resident asked to leave it at the gate.");
        assertThat(kept.get("actor").asString()).isEqualTo("Ramesh Yadav");

        // The guard sees it waiting; an approved delivery goes up and leaves no parcel.
        assertThat(sendOk("GET", "/api/v1/parcels", null, w.guardToken()).get("totalElements").asInt()).isOne();
        String approved = sendOk("POST", "/api/v1/deliveries", Map.of("category", "GROCERY", "company", "FreshCart",
                "agentName", "Imran", "flatId", w.flat101()), w.guardToken()).get("id").asString();
        sendOk("POST", "/api/v1/deliveries/" + approved + "/approve", null, w.resident101Token());
        assertThat(sendOk("GET", "/api/v1/parcels", null, w.guardToken()).get("totalElements").asInt()).isOne();
    }

    @Test
    void theGuardGivesAParcelBackToTheCourierWithAReason() throws Exception {
        String id = receive(w, "Blue Dart", null).get("id").asString();
        send("POST", "/api/v1/parcels/" + id + "/return", Map.of("reason", " "), w.guardToken())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("reason"));

        JsonNode returned = sendOk("POST", "/api/v1/parcels/" + id + "/return",
                Map.of("reason", "Wrong flat on the label"), w.guardToken());
        assertThat(returned.get("status").asString()).isEqualTo("RETURNED");
        assertThat(returned.get("returnReason").asString()).isEqualTo("Wrong flat on the label");
        assertThat(returned.get("closedBy").asString()).isEqualTo("Ramesh Yadav");
        assertThat(titles(returned)).containsExactly("Received at Main Gate", "Returned to the courier");
        JsonNode told = notifications(w.resident101Token()).getFirst();
        assertThat(told.get("title").asString()).isEqualTo("Parcel from Blue Dart returned to the courier");
        assertThat(told.get("body").asString()).isEqualTo("Reason: Wrong flat on the label");

        handOver(id, "123456", w.guardToken()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("This parcel was returned to the courier."));
        send("POST", "/api/v1/parcels/" + id + "/return", Map.of("reason", "Again"), w.guardToken())
                .andExpect(status().isConflict());
        assertThat(sendOk("GET", "/api/v1/parcels?scope=HISTORY", null, w.adminToken()).get("totalElements").asInt())
                .isOne();
    }

    // ------------------------------------------------------------------ who may do what

    @Test
    void onlyGuardsOnDutyHandleParcelsAndOtherSocietiesSeeNothing() throws Exception {
        String id = receive(w, "Amazon", null).get("id").asString();
        String code = codeOf(id, w.resident101Token());

        // Residents and the office cannot log or hand over parcels.
        for (String token : List.of(w.resident101Token(), w.adminToken())) {
            send("POST", "/api/v1/parcels", Map.of("flatId", w.flat101(), "courier", "X"), token)
                    .andExpect(status().isForbidden());
            handOver(id, code, token).andExpect(status().isForbidden());
            send("POST", "/api/v1/parcels/" + id + "/return", Map.of("reason", "No"), token)
                    .andExpect(status().isForbidden());
        }

        // A guard off duty is refused until the shift starts.
        sendOk("POST", "/api/v1/guards/me/duty", Map.of("onDuty", false), w.guardToken());
        send("POST", "/api/v1/parcels", Map.of("flatId", w.flat101(), "courier", "X"), w.guardToken())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("GUARD_OFF_DUTY"));
        handOver(id, code, w.guardToken()).andExpect(jsonPath("$.code").value("GUARD_OFF_DUTY"));
        sendOk("POST", "/api/v1/guards/me/duty", Map.of("onDuty", true), w.guardToken());

        // Another society: its guard cannot log for our flats, and nobody there finds our parcel.
        World other = worlds().build("Other Parcel Society");
        send("POST", "/api/v1/parcels", Map.of("flatId", w.flat101(), "courier", "X"), other.guardToken())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FLAT"));
        handOver(id, code, other.guardToken()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PARCEL_NOT_FOUND"));
        send("POST", "/api/v1/parcels/" + id + "/return", Map.of("reason", "No"), other.guardToken())
                .andExpect(status().isNotFound());
        for (String token : List.of(other.adminToken(), other.resident101Token(), other.guardToken())) {
            send("GET", "/api/v1/parcels/" + id, null, token).andExpect(status().isNotFound());
            assertThat(sendOk("GET", "/api/v1/parcels", null, token).get("totalElements").asInt()).isZero();
        }
        send("POST", "/api/v1/parcels/" + id + "/new-code", null, other.resident101Token())
                .andExpect(status().isNotFound());

        // The guard's search by flat number or courier.
        assertThat(sendOk("GET", "/api/v1/parcels?q=101", null, w.guardToken()).get("totalElements").asInt()).isOne();
        assertThat(sendOk("GET", "/api/v1/parcels?q=amaz", null, w.guardToken()).get("totalElements").asInt()).isOne();
        assertThat(sendOk("GET", "/api/v1/parcels?q=zomato", null, w.guardToken()).get("totalElements").asInt())
                .isZero();
        assertThat(sendOk("GET", "/api/v1/parcels?flatId=" + w.flat102(), null, w.guardToken()).get("totalElements")
                .asInt()).isZero();

        assertThat(sendOk("POST", "/api/v1/parcels/" + id + "/handover", Map.of("code", code), w.guardToken())
                .get("status").asString()).isEqualTo("COLLECTED");
    }

    // ------------------------------------------------------------------ lockers and retention

    @Test
    void aParcelInALockerIsCollectedAtTheLockerWithTheSameCode() throws Exception {
        ParcelDtos.ParcelResponse stored = parcelService.lockerDeposit(w.flat101(), w.gateId(), "Blue Dart", 1, "L-07");
        String id = stored.id().toString();
        assertThat(stored.collectionCode()).as("the locker adapter does not see the code in the response").isNull();

        JsonNode parcel = sendOk("GET", "/api/v1/parcels/" + id, null, w.resident101Token());
        assertThat(parcel.get("storage").asString()).isEqualTo("LOCKER");
        assertThat(parcel.get("lockerRef").asString()).isEqualTo("L-07");
        assertThat(parcel.get("receivedBy").isNull()).isTrue();
        String code = parcel.get("collectionCode").asString();
        assertThat(notifications(w.resident101Token()).getFirst().get("title").asString())
                .isEqualTo("Parcel from Blue Dart is at locker L-07");

        handOver(id, code, w.guardToken()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PARCEL_IN_LOCKER"));
        sendOk("POST", "/api/v1/parcels/" + id + "/new-code", null, w.resident101Token());

        ParcelDtos.ParcelResponse picked = parcelService.lockerPickup(stored.id());
        assertThat(picked.status().name()).isEqualTo("COLLECTED");
        assertThat(picked.closedBy()).isNull();
        JsonNode after = sendOk("GET", "/api/v1/parcels/" + id, null, w.resident101Token());
        assertThat(titles(after)).containsExactly("Put into locker L-07", "New collection code",
                "Collected from locker L-07");
        assertThat(notifications(w.resident101Token()).getFirst().get("body").asString())
                .isEqualTo("Taken from locker L-07 with the collection code.");
        assertThat(parcelService.lockerPickup(stored.id()).status().name()).as("told twice, recorded once")
                .isEqualTo("COLLECTED");
        assertThat(titles(sendOk("GET", "/api/v1/parcels/" + id, null, w.resident101Token()))).hasSize(3);
    }

    @Test
    void closedParcelsLoseTheirNotesAfterTheRetentionPeriod() throws Exception {
        String waiting = receive(w, "Amazon", "Medicine, keep cool").get("id").asString();
        String id = receive(w, "Myntra", "Soft packet").get("id").asString();
        Instant closedAt = Instant.parse(sendOk("POST", "/api/v1/parcels/" + id + "/handover",
                Map.of("code", codeOf(id, w.resident101Token()), "collectedBy", "Sunita (house help)"), w.guardToken())
                .get("closedAt").asString());

        // The society keeps visitor data for 365 days (the default).
        parcelService.anonymizeExpired(closedAt.plus(Duration.ofDays(364)));
        JsonNode kept = sendOk("GET", "/api/v1/parcels/" + id, null, w.resident101Token());
        assertThat(kept.get("description").asString()).isEqualTo("Soft packet");
        assertThat(kept.get("collectedBy").asString()).isEqualTo("Sunita (house help)");
        assertThat(parcelService.anonymizeExpired(closedAt.plus(Duration.ofDays(366)))).isPositive();

        JsonNode closed = sendOk("GET", "/api/v1/parcels/" + id, null, w.resident101Token());
        assertThat(closed.get("description").isNull()).isTrue();
        assertThat(closed.get("collectedBy").isNull()).isTrue();
        assertThat(titles(closed)).containsExactly("Received at Main Gate", "Collected at Main Gate");
        assertThat(sendOk("GET", "/api/v1/parcels/" + waiting, null, w.resident101Token()).get("description")
                .asString()).as("a parcel still waiting keeps its note").isEqualTo("Medicine, keep cool");
    }
}
