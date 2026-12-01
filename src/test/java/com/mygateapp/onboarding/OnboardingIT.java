package com.mygateapp.onboarding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.World;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.JsonNode;

/**
 * "Add Home": a new number signs in, finds the society, building and flat, asks to join, and the society office
 * approves or rejects it through the existing resident endpoints.
 */
class OnboardingIT extends IntegrationTest {

    private static final byte[] PDF = "%PDF-1.4\n% test sale deed\n".getBytes(StandardCharsets.US_ASCII);

    World world;
    String societyName;

    @BeforeEach
    void setUp() throws Exception {
        societyName = "Onboarding Heights " + Integer.toString(ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE), 36);
        world = worlds().build(societyName);
    }

    /** Signs in a brand-new number and sets the name, as the app's profile setup does. */
    private String newcomer(String name) throws Exception {
        String token = accessToken(randomMobile());
        sendOk("PATCH", "/api/v1/users/me", Map.of("name", name), token);
        return token;
    }

    private JsonNode request(String token, UUID flatId, String relation, String status) throws Exception {
        return sendOk("POST", "/api/v1/onboarding/flat-requests",
                Map.of("flatId", flatId, "relation", relation, "occupancyStatus", status), token);
    }

    private List<JsonNode> notifications(String token) throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/notifications?size=50", null, token);
        return StreamSupport.stream(page.get("content").spliterator(), false).toList();
    }

    private List<JsonNode> list(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).toList();
    }

    @Test
    void newNumberSignsInButHasNoSocietyAccess() throws Exception {
        String mobile = randomMobile();
        JsonNode tokens = login(mobile);
        assertThat(tokens.get("user").get("role").isNull()).isTrue();
        assertThat(tokens.get("user").get("profileComplete").asBoolean()).isFalse();
        String token = tokens.get("accessToken").asString();

        getWith("/api/v1/users/me", token).andExpect(status().isOk())
                .andExpect(jsonPath("$.mobile").value(mobile))
                .andExpect(jsonPath("$.memberships").isEmpty());
        send("GET", "/api/v1/society/flats", null, token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NO_ACTIVE_MEMBERSHIP"));
        send("GET", "/api/v1/residents/dashboard", null, token).andExpect(status().isForbidden());
        send("GET", "/api/v1/flats/" + world.flat101() + "/family-members", null, token).andExpect(status().isForbidden());
        assertThat(sendOk("GET", "/api/v1/onboarding/flat-requests", null, token)).isEmpty();

        // A name is needed before asking to join.
        send("POST", "/api/v1/onboarding/flat-requests",
                Map.of("flatId", world.flat201(), "relation", "OWNER", "occupancyStatus", "RESIDING"), token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
    }

    @Test
    void directoryListsCountriesCitiesSocietiesBuildingsAndFlats() throws Exception {
        String token = newcomer("Lookup Person");

        JsonNode countries = sendOk("GET", "/api/v1/onboarding/countries", null, token);
        assertThat(list(countries)).anyMatch(c -> c.get("name").asString().equals("India") && c.get("societies").asLong() > 0);

        JsonNode cities = sendOk("GET", "/api/v1/onboarding/cities?country=India", null, token);
        JsonNode pune = list(cities).stream().filter(c -> c.get("name").asString().equals("Pune")).findFirst().orElseThrow();
        assertThat(pune.get("popular").asBoolean()).isTrue();
        assertThat(pune.get("state").asString()).isEqualTo("Maharashtra");
        assertThat(list(sendOk("GET", "/api/v1/onboarding/cities?q=pun", null, token)))
                .allMatch(c -> c.get("name").asString().toLowerCase().contains("pun"))
                .allMatch(c -> !c.get("popular").asBoolean());

        JsonNode societies = sendOk("GET", "/api/v1/onboarding/societies?city=pune&q=" + societyName.substring(11), null, token);
        assertThat(societies).hasSize(1);
        assertThat(societies.get(0).get("id").asString()).isEqualTo(world.societyId().toString());
        assertThat(societies.get(0).get("name").asString()).isEqualTo(societyName);
        assertThat(societies.get(0).get("address").asString()).isEqualTo("1 MG Road");
        assertThat(societies.get(0).has("contactPhone")).isFalse();

        JsonNode buildings = sendOk("GET", "/api/v1/onboarding/societies/" + world.societyId() + "/buildings", null, token);
        assertThat(buildings).hasSize(1);
        assertThat(buildings.get(0).get("id").asString()).isEqualTo(world.towerId().toString());
        assertThat(buildings.get(0).get("code").asString()).isEqualTo("A");
        assertThat(buildings.get(0).get("name").asString()).isEqualTo("Tower A");

        JsonNode flats = sendOk("GET", "/api/v1/onboarding/buildings/" + world.towerId() + "/flats", null, token);
        assertThat(list(flats).stream().map(f -> f.get("number").asString()).toList())
                .containsExactly("101", "102", "103", "104", "201", "202", "203", "204");
        assertThat(flats.get(0).get("label").asString()).isEqualTo("A-101");
        assertThat(flats.get(0).get("floor").asInt()).isEqualTo(1);
        assertThat(flats.get(0).has("residents")).isFalse();
        assertThat(list(sendOk("GET", "/api/v1/onboarding/buildings/" + world.towerId() + "/flats?q=20", null, token)))
                .hasSize(4);

        send("GET", "/api/v1/onboarding/societies/" + UUID.randomUUID() + "/buildings", null, token)
                .andExpect(status().isNotFound());
        send("GET", "/api/v1/onboarding/buildings/" + UUID.randomUUID() + "/flats", null, token)
                .andExpect(status().isNotFound());
    }

    @Test
    void tenantRequestWithDocumentIsApprovedByTheOffice() throws Exception {
        String token = newcomer("Ravi Kumar");
        String ownerMobile = randomMobile();
        Map<String, Object> data = new HashMap<>(Map.of("flatId", world.flat201(), "relation", "TENANT",
                "occupancyStatus", "MOVING_IN", "ownerName", "Suresh Rao", "ownerMobile", ownerMobile));
        MockMultipartFile part = new MockMultipartFile("data", "", MediaType.APPLICATION_JSON_VALUE,
                objectMapper.writeValueAsBytes(data));
        MockMultipartFile agreement = new MockMultipartFile("documents", "agreement.pdf", "application/pdf", PDF);
        JsonNode created = body(mvc.perform(multipart("/api/v1/onboarding/flat-requests").file(part).file(agreement)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andReturn());
        String id = created.get("id").asString();
        assertThat(created.get("status").asString()).isEqualTo("PENDING");
        assertThat(created.get("relation").asString()).isEqualTo("TENANT");
        assertThat(created.get("occupancy").asString()).isEqualTo("TENANT");
        assertThat(created.get("occupancyStatus").asString()).isEqualTo("MOVING_IN");
        assertThat(created.get("flat").get("label").asString()).isEqualTo("A-201");
        assertThat(created.get("building").asString()).isEqualTo("Tower A");
        assertThat(created.get("society").get("name").asString()).isEqualTo(societyName);
        assertThat(created.get("ownerName").asString()).isEqualTo("Suresh Rao");
        assertThat(created.get("ownerMobile").asString()).isEqualTo(ownerMobile);
        assertThat(created.get("cancellable").asBoolean()).isTrue();
        assertThat(created.get("documents")).hasSize(1);
        assertThat(created.get("documents").get(0).get("kind").asString()).isEqualTo("RENTAL_AGREEMENT");
        assertThat(created.get("documents").get(0).get("contentType").asString()).isEqualTo("application/pdf");

        // Still no access while pending.
        send("GET", "/api/v1/society/flats", null, token).andExpect(status().isForbidden());

        // The office sees it in the pending list it already uses, with the new details.
        JsonNode pending = sendOk("GET", "/api/v1/residents?status=PENDING&societyId=" + world.societyId(), null,
                world.adminToken());
        JsonNode row = list(pending.get("content")).stream().filter(r -> r.get("id").asString().equals(id))
                .findFirst().orElseThrow();
        assertThat(row.get("name").asString()).isEqualTo("Ravi Kumar");
        assertThat(row.get("occupancy").asString()).isEqualTo("TENANT");
        assertThat(row.get("selfRequested").asBoolean()).isTrue();
        assertThat(row.get("relation").asString()).isEqualTo("TENANT");
        assertThat(row.get("ownerName").asString()).isEqualTo("Suresh Rao");
        assertThat(row.get("documents").get(0).get("url").asString()).contains("/api/v1/files/");
        assertThat(notifications(world.adminToken())).anyMatch(n -> n.get("title").asString().equals("New resident request")
                && n.get("body").asString().startsWith("Ravi Kumar wants to join A-201 as tenant (moving in). Owner: Suresh Rao")
                && n.get("body").asString().endsWith("1 document attached."));

        sendOk("POST", "/api/v1/residents/" + id + "/approve", null, world.adminToken());

        getWith("/api/v1/users/me", token).andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("RESIDENT"))
                .andExpect(jsonPath("$.resident.flats[0].label").value("A-201"))
                .andExpect(jsonPath("$.resident.occupancy").value("TENANT"));
        send("GET", "/api/v1/society/flats", null, token).andExpect(status().isOk());
        JsonNode mine = sendOk("GET", "/api/v1/onboarding/flat-requests", null, token);
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).get("status").asString()).isEqualTo("ACTIVE");
        assertThat(mine.get(0).get("primary").asBoolean()).isTrue();
        assertThat(mine.get(0).get("cancellable").asBoolean()).isFalse();
        assertThat(notifications(token)).anyMatch(n -> n.get("title").asString().equals("Residence approved")
                && n.get("referenceType").asString().equals("RESIDENCE")
                && n.get("referenceId").asString().equals(id));
    }

    @Test
    void rejectionIsShownWithItsReasonAndTheFlatCanBeRequestedAgain() throws Exception {
        String token = newcomer("Meera Shah");
        String id = request(token, world.flat102(), "OWNER", "VACANT").get("id").asString();

        sendOk("POST", "/api/v1/residents/" + id + "/reject", Map.of("reason", "The owner is already registered"),
                world.adminToken());

        assertThat(notifications(token)).anyMatch(n -> n.get("title").asString().equals("Request not approved")
                && n.get("body").asString().equals("Your request for A-102 was not approved. Reason: The owner is already registered"));
        JsonNode mine = sendOk("GET", "/api/v1/onboarding/flat-requests", null, token);
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).get("status").asString()).isEqualTo("REJECTED");
        assertThat(mine.get(0).get("rejectionReason").asString()).isEqualTo("The owner is already registered");
        assertThat(mine.get(0).get("cancellable").asBoolean()).isFalse();
        send("GET", "/api/v1/society/flats", null, token).andExpect(status().isForbidden());

        // Asking again replaces the rejected entry in the list.
        String again = request(token, world.flat102(), "CO_OWNER", "RESIDING").get("id").asString();
        mine = sendOk("GET", "/api/v1/onboarding/flat-requests", null, token);
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).get("id").asString()).isEqualTo(again);
        assertThat(mine.get(0).get("relation").asString()).isEqualTo("CO_OWNER");
        assertThat(mine.get(0).get("occupancy").asString()).isEqualTo("OWNER");
    }

    @Test
    void pendingRequestCanBeWithdrawnOnlyByItsRequester() throws Exception {
        String token = newcomer("Anil Joshi");
        String id = request(token, world.flat201(), "OWNER", "RESIDING").get("id").asString();
        getWith("/api/v1/users/me", token).andExpect(jsonPath("$.memberships[0].status").value("PENDING"));

        String stranger = newcomer("Someone Else");
        send("DELETE", "/api/v1/onboarding/flat-requests/" + id, null, stranger).andExpect(status().isNotFound());

        send("DELETE", "/api/v1/onboarding/flat-requests/" + id, null, token).andExpect(status().isNoContent());
        assertThat(sendOk("GET", "/api/v1/onboarding/flat-requests", null, token)).isEmpty();
        getWith("/api/v1/users/me", token).andExpect(jsonPath("$.memberships").isEmpty());
        send("DELETE", "/api/v1/onboarding/flat-requests/" + id, null, token).andExpect(status().isNotFound());
        send("GET", "/api/v1/residents/" + id, null, world.adminToken()).andExpect(status().isNotFound());

        // An approved flat cannot be withdrawn from here.
        String flat202 = sendOk("GET", "/api/v1/onboarding/buildings/" + world.towerId() + "/flats?q=202", null, token)
                .get(0).get("id").asString();
        String approved = request(token, UUID.fromString(flat202), "OWNER", "RESIDING").get("id").asString();
        sendOk("POST", "/api/v1/residents/" + approved + "/approve", null, world.adminToken());
        send("DELETE", "/api/v1/onboarding/flat-requests/" + approved, null, token)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FLAT_REQUEST_NOT_PENDING"));
    }

    @Test
    void requestRules() throws Exception {
        String token = newcomer("Rule Checker");

        // Tenants cannot say the flat is let out; owners' family cannot say it is empty.
        send("POST", "/api/v1/onboarding/flat-requests",
                Map.of("flatId", world.flat201(), "relation", "TENANT", "occupancyStatus", "LET_OUT"), token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("occupancyStatus"));
        send("POST", "/api/v1/onboarding/flat-requests",
                Map.of("flatId", world.flat201(), "relation", "OWNER_FAMILY", "occupancyStatus", "VACANT"), token)
                .andExpect(status().isBadRequest());
        // The owner's number must not be the tenant's own.
        String own = sendOk("GET", "/api/v1/users/me", null, token).get("mobile").asString();
        send("POST", "/api/v1/onboarding/flat-requests", Map.of("flatId", world.flat201(), "relation", "TENANT",
                "occupancyStatus", "RESIDING", "ownerMobile", own), token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("ownerMobile"));
        send("POST", "/api/v1/onboarding/flat-requests",
                Map.of("flatId", UUID.randomUUID(), "relation", "OWNER", "occupancyStatus", "RESIDING"), token)
                .andExpect(status().isNotFound());

        // One open request per flat, and at most three waiting.
        request(token, world.flat201(), "OWNER", "RESIDING");
        send("POST", "/api/v1/onboarding/flat-requests",
                Map.of("flatId", world.flat201(), "relation", "TENANT", "occupancyStatus", "RESIDING"), token)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RESIDENT_ALREADY_LINKED"));
        request(token, world.flat101(), "OWNER", "LET_OUT");
        request(token, world.flat102(), "CO_OWNER", "MOVING_IN");
        JsonNode buildingFlats = sendOk("GET", "/api/v1/onboarding/buildings/" + world.towerId() + "/flats?q=203", null, token);
        send("POST", "/api/v1/onboarding/flat-requests", Map.of("flatId", buildingFlats.get(0).get("id").asString(),
                "relation", "OWNER", "occupancyStatus", "RESIDING"), token)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FLAT_REQUEST_LIMIT"));
    }

    @Test
    void existingResidentCanAddAnotherFlatAndKeepsAccess() throws Exception {
        JsonNode created = request(world.resident101Token(), world.flat201(), "OWNER", "LET_OUT");
        assertThat(created.get("status").asString()).isEqualTo("PENDING");
        send("GET", "/api/v1/society/flats", null, world.resident101Token()).andExpect(status().isOk());
        JsonNode mine = sendOk("GET", "/api/v1/onboarding/flat-requests", null, world.resident101Token());
        assertThat(list(mine).stream().map(m -> m.get("status").asString()).toList()).containsExactly("ACTIVE", "PENDING");
        assertThat(mine.get(0).get("flat").get("label").asString()).isEqualTo("A-101");
        assertThat(mine.get(0).get("selfRequested").asBoolean()).isFalse();
    }

    @Test
    void ownersFamilyMemberIsListedInMyFamilyOnceApproved() throws Exception {
        String token = newcomer("Kavya Mehta");
        String id = request(token, world.flat101(), "OWNER_FAMILY", "RESIDING").get("id").asString();
        sendOk("POST", "/api/v1/residents/" + id + "/approve", null, world.adminToken());

        getWith("/api/v1/users/me", token).andExpect(jsonPath("$.role").value("RESIDENT"));
        JsonNode family = sendOk("GET", "/api/v1/flats/" + world.flat101() + "/family-members", null,
                world.resident101Token());
        assertThat(list(family)).anyMatch(f -> f.get("name").asString().equals("Kavya Mehta")
                && f.get("appAccess").asBoolean());
    }

    @Test
    void testNotificationReachesTheCaller() throws Exception {
        send("POST", "/api/v1/notifications/test", null, world.resident101Token()).andExpect(status().isNoContent());
        assertThat(notifications(world.resident101Token())).anyMatch(n -> n.get("title").asString().equals("Test notification"));

        String newcomer = newcomer("No Society Yet");
        send("POST", "/api/v1/notifications/test", null, newcomer).andExpect(status().isNoContent());
        assertThat(notifications(newcomer)).anyMatch(n -> n.get("title").asString().equals("Test notification"));
    }
}
