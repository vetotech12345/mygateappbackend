package com.mygateapp.domesticstaff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * V18: residents register their own domestic help; the society office approves people new to the society; one person
 * is stored once per society and linked to every flat that adds them; residents remove them again.
 */
class StaffRegistrationIT extends IntegrationTest {

    private static final String STAFF = "/api/v1/domestic-staff";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    World world;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Registration Society");
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void newHelpWaitsForTheOfficeAndOnlyThenWorksAtTheGate() throws Exception {
        String mobile = randomMobile();
        LocalDate since = LocalDate.now(clock.withZone(ZoneId.of("Asia/Kolkata"))).minusYears(1);
        JsonNode result = register(world.resident101Token(), world.flat101(), "Meena Kumari", mobile, "BABYSITTER", since);
        assertThat(result.get("outcome").asString()).isEqualTo("SUBMITTED");
        JsonNode staff = result.get("staff");
        String id = staff.get("id").asString();
        assertThat(staff.get("approvalStatus").asString()).isEqualTo("PENDING");
        assertThat(staff.get("status").asString()).isEqualTo("INACTIVE");
        assertThat(staff.get("category").asString()).isEqualTo("BABYSITTER");
        assertThat(staff.get("registeredFlat").get("id").asString()).isEqualTo(world.flat101().toString());
        assertThat(staff.get("registeredBy").asString()).isNotBlank();
        assertThat(staff.get("submittedAt").isNull()).isFalse();
        assertThat(flatIds(staff)).containsExactly(world.flat101().toString());

        // The resident sees it with its status; nobody at the gate does, and the gate cannot let them in.
        getWith(STAFF + "/mine", world.resident101Token())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].approvalStatus").value("PENDING"));
        getWith(STAFF, world.resident101Token()).andExpect(jsonPath("$.totalElements").value(0));
        getWith(STAFF, world.guardToken()).andExpect(jsonPath("$.totalElements").value(0));
        send("POST", STAFF + "/" + id + "/check-in", null, world.guardToken())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STAFF_INACTIVE"));

        // The office is told and finds it in the approval queue.
        assertThat(titles(world.adminToken())).contains("Domestic help to approve");
        getWith(STAFF + "?approval=PENDING", world.adminToken())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(id));

        // The resident adds the photo while it waits.
        JsonNode withPhoto = uploadPhoto(id, world.resident101Token()).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString().transform(this::readTree);
        assertThat(withPhoto.get("photoUrl").asString()).isNotBlank();

        JsonNode approved = sendOk("POST", STAFF + "/" + id + "/approve", Map.of("passNumber", "GR-S-2001"), world.adminToken());
        assertThat(approved.get("approvalStatus").asString()).isEqualTo("APPROVED");
        assertThat(approved.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(approved.get("passNumber").asString()).isEqualTo("GR-S-2001");
        assertThat(approved.get("decidedAt").isNull()).isFalse();
        assertThat(notifications(world.resident101Token())).anySatisfy(n -> {
            assertThat(n.get("type").asString()).isEqualTo("DOMESTIC_HELP_UPDATE");
            assertThat(n.get("title").asString()).isEqualTo("Meena Kumari approved");
            assertThat(n.get("referenceId").asString()).isEqualTo(id);
        });
        send("POST", STAFF + "/" + id + "/approve", null, world.adminToken())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STAFF_REGISTRATION_CLOSED"));

        // After approval the face the gate checks is the office's to change.
        uploadPhoto(id, world.resident101Token()).andExpect(status().isForbidden());

        sendOk("POST", STAFF + "/" + id + "/check-in", null, world.guardToken());
        assertThat(titles(world.resident101Token())).contains("Meena Kumari has arrived");
        getWith(STAFF + "/attendance?staffId=" + id, world.resident101Token()).andExpect(jsonPath("$.totalElements").value(1));

        assertThat(auditActions(id)).contains("STAFF_REGISTRATION_SUBMITTED", "STAFF_REGISTRATION_APPROVED");
    }

    @Test
    void onePersonIsStoredOnceAndLinkedToEveryFlatThatAddsThem() throws Exception {
        String mobile = randomMobile();
        String id = sendOk("POST", STAFF, Map.of("name", "Sunita Devi", "mobile", mobile, "category", "MAID",
                "flatIds", List.of(world.flat101())), world.adminToken()).get("id").asString();

        // Another flat adds her by her number, with the "+91" written out and a different spelling of the name.
        JsonNode linked = register(world.resident102Token(), world.flat102(), "Sunitha", "+91" + mobile, "COOK", null);
        assertThat(linked.get("outcome").asString()).isEqualTo("LINKED");
        assertThat(linked.get("staff").get("id").asString()).isEqualTo(id);
        assertThat(linked.get("staff").get("name").asString()).isEqualTo("Sunita Devi");
        assertThat(linked.get("staff").get("category").asString()).isEqualTo("MAID");
        assertThat(linked.get("staff").get("approvalStatus").asString()).isEqualTo("APPROVED");
        // Residents only see their own flat, never where else she works.
        assertThat(flatIds(linked.get("staff"))).containsExactly(world.flat102().toString());
        assertThat(flatIds(sendOk("GET", STAFF + "/" + id, null, world.resident101Token())))
                .containsExactly(world.flat101().toString());
        assertThat(flatIds(sendOk("GET", STAFF + "/" + id, null, world.adminToken())))
                .containsExactlyInAnyOrder(world.flat101().toString(), world.flat102().toString());

        assertThat(register(world.resident102Token(), world.flat102(), "Sunita Devi", mobile, "MAID", null)
                .get("outcome").asString()).isEqualTo("ALREADY_ADDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM domestic_staff WHERE mobile LIKE ?", Integer.class,
                "%" + mobile)).isEqualTo(1);

        // A registration still waiting for the office: the second flat joins it and does not see who registered it.
        String newcomer = randomMobile();
        String pendingId = register(world.resident101Token(), world.flat101(), "Raju Kumar", newcomer, "DRIVER", null)
                .get("staff").get("id").asString();
        JsonNode joined = register(world.resident102Token(), world.flat102(), "Raju", newcomer, "DRIVER", null);
        assertThat(joined.get("outcome").asString()).isEqualTo("LINKED_PENDING");
        assertThat(joined.get("staff").get("id").asString()).isEqualTo(pendingId);
        assertThat(joined.get("staff").get("registeredFlat").isNull()).isTrue();
        assertThat(joined.get("staff").get("registeredBy").isNull()).isTrue();
        // ...and both flats hear about the decision.
        sendOk("POST", STAFF + "/" + pendingId + "/approve", null, world.adminToken());
        assertThat(titles(world.resident102Token())).contains("Raju Kumar approved");

        // Someone the office deactivated cannot be added by residents.
        String blocked = randomMobile();
        String blockedId = sendOk("POST", STAFF, Map.of("name", "Kamla Bai", "mobile", blocked, "category", "CLEANER"),
                world.adminToken()).get("id").asString();
        sendOk("PATCH", STAFF + "/" + blockedId + "/status", Map.of("status", "INACTIVE"), world.adminToken());
        send("POST", STAFF + "/registrations", registration(world.flat101(), "Kamla Bai", blocked, "CLEANER", null),
                world.resident101Token()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STAFF_INACTIVE"));
    }

    @Test
    void aRejectionShowsTheReasonAndTheResidentCanCorrectAndResubmit() throws Exception {
        String id = register(world.resident101Token(), world.flat101(), "Geeta Rani", randomMobile(), "COOK", null)
                .get("staff").get("id").asString();
        send("POST", STAFF + "/" + id + "/reject", Map.of("reason", " "), world.adminToken()).andExpect(status().isBadRequest());
        JsonNode rejected = sendOk("POST", STAFF + "/" + id + "/reject",
                Map.of("reason", "Police verification is missing"), world.adminToken());
        assertThat(rejected.get("approvalStatus").asString()).isEqualTo("REJECTED");
        assertThat(rejected.get("status").asString()).isEqualTo("INACTIVE");
        assertThat(notifications(world.resident101Token())).anySatisfy(n -> {
            assertThat(n.get("title").asString()).isEqualTo("Geeta Rani not approved");
            assertThat(n.get("body").asString()).contains("Police verification is missing");
        });
        getWith(STAFF + "/mine", world.resident101Token())
                .andExpect(jsonPath("$.content[0].approvalStatus").value("REJECTED"))
                .andExpect(jsonPath("$.content[0].rejectionReason").value("Police verification is missing"));
        send("POST", STAFF + "/" + id + "/reject", Map.of("reason", "Again"), world.adminToken())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STAFF_REGISTRATION_CLOSED"));
        send("POST", STAFF + "/" + id + "/check-in", null, world.guardToken()).andExpect(status().isConflict());

        // Only residents of the flat that registered her may change it.
        Map<String, Object> corrected = new HashMap<>(Map.of("name", "Geeta Rani Sharma", "mobile", randomMobile(),
                "category", "CARETAKER"));
        send("PUT", STAFF + "/registrations/" + id, corrected, world.resident102Token()).andExpect(status().isForbidden());
        int officeNotifications = titles(world.adminToken()).size();
        JsonNode resubmitted = sendOk("PUT", STAFF + "/registrations/" + id, corrected, world.resident101Token());
        assertThat(resubmitted.get("approvalStatus").asString()).isEqualTo("PENDING");
        assertThat(resubmitted.get("name").asString()).isEqualTo("Geeta Rani Sharma");
        assertThat(resubmitted.get("category").asString()).isEqualTo("CARETAKER");
        assertThat(resubmitted.get("rejectionReason").isNull()).isTrue();
        assertThat(titles(world.adminToken())).hasSize(officeNotifications + 1);

        // The existing staff page approves by switching the registration on.
        JsonNode activated = sendOk("PATCH", STAFF + "/" + id + "/status", Map.of("status", "ACTIVE"), world.adminToken());
        assertThat(activated.get("approvalStatus").asString()).isEqualTo("APPROVED");
        assertThat(activated.get("status").asString()).isEqualTo("ACTIVE");
        send("PUT", STAFF + "/registrations/" + id, corrected, world.resident101Token())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STAFF_REGISTRATION_CLOSED"));
        assertThat(auditActions(id)).contains("STAFF_REGISTRATION_REJECTED", "STAFF_REGISTRATION_RESUBMITTED",
                "STAFF_REGISTRATION_APPROVED");
    }

    @Test
    void residentsRemoveHelpFromTheirFlatAndAnOpenRegistrationIsWithdrawnWithTheLastFlat() throws Exception {
        String mobile = randomMobile();
        String id = register(world.resident101Token(), world.flat101(), "Pooja Devi", mobile, "MAID", null)
                .get("staff").get("id").asString();
        register(world.resident102Token(), world.flat102(), "Pooja Devi", mobile, "MAID", null);

        send("DELETE", STAFF + "/" + id + "/flats/" + world.flat101(), null, world.resident102Token())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_FLAT_RESIDENT"));
        send("DELETE", STAFF + "/" + id + "/flats/" + world.flat101(), null, world.resident101Token())
                .andExpect(status().isNoContent());
        send("DELETE", STAFF + "/" + id + "/flats/" + world.flat101(), null, world.resident101Token())
                .andExpect(status().isNotFound());
        getWith(STAFF + "/mine", world.resident101Token()).andExpect(jsonPath("$.totalElements").value(0));
        // The other flat still wants her and now looks after the registration.
        getWith(STAFF + "/mine", world.resident102Token())
                .andExpect(jsonPath("$.content[0].approvalStatus").value("PENDING"))
                .andExpect(jsonPath("$.content[0].registeredFlat.id").value(world.flat102().toString()));

        send("DELETE", STAFF + "/" + id + "/flats/" + world.flat102(), null, world.resident102Token())
                .andExpect(status().isNoContent());
        getWith(STAFF + "/" + id, world.adminToken()).andExpect(jsonPath("$.approvalStatus").value("CANCELLED"));
        getWith(STAFF + "?approval=PENDING", world.adminToken()).andExpect(jsonPath("$.totalElements").value(0));

        // Adding her again submits a new registration of the same record.
        JsonNode again = register(world.resident101Token(), world.flat101(), "Pooja Devi", mobile, "MAID", null);
        assertThat(again.get("outcome").asString()).isEqualTo("SUBMITTED");
        assertThat(again.get("staff").get("id").asString()).isEqualTo(id);

        // Approved help the office linked is removed the same way and stops showing (and notifying) for the flat.
        String officeId = sendOk("POST", STAFF, Map.of("name", "Mohan Lal", "mobile", randomMobile(), "category", "DRIVER",
                "flatIds", List.of(world.flat101())), world.adminToken()).get("id").asString();
        send("DELETE", STAFF + "/" + officeId + "/flats/" + world.flat101(), null, world.resident101Token())
                .andExpect(status().isNoContent());
        getWith(STAFF, world.resident101Token()).andExpect(jsonPath("$.totalElements").value(0));
        getWith(STAFF + "/" + officeId, world.adminToken()).andExpect(jsonPath("$.approvalStatus").value("APPROVED"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(auditActions(id)).contains("STAFF_FLAT_UNLINKED");
    }

    @Test
    void registrationsStayInsideTheResidentsFlatsAndSociety() throws Exception {
        send("POST", STAFF + "/registrations", registration(world.flat102(), "Asha Devi", randomMobile(), "MAID", null),
                world.resident101Token()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_FLAT_RESIDENT"));
        send("POST", STAFF + "/registrations", registration(world.flat101(), "Asha Devi", randomMobile(), "MAID", null),
                world.guardToken()).andExpect(status().isForbidden());
        send("POST", STAFF + "/registrations", registration(world.flat101(), "Asha Devi", "12345", "MAID", null),
                world.resident101Token()).andExpect(status().isBadRequest());
        Map<String, Object> future = registration(world.flat101(), "Asha Devi", randomMobile(), "MAID",
                LocalDate.now(clock.withZone(ZoneId.of("Asia/Kolkata"))).plusDays(2));
        send("POST", STAFF + "/registrations", future, world.resident101Token()).andExpect(status().isBadRequest());

        String id = register(world.resident101Token(), world.flat101(), "Asha Devi", randomMobile(), "MAID", null)
                .get("staff").get("id").asString();
        send("POST", STAFF + "/" + id + "/approve", null, world.resident101Token()).andExpect(status().isForbidden());

        // Another society's office and residents cannot see or decide on it.
        World other = worlds().build("Other Registration Society");
        send("POST", STAFF + "/" + id + "/approve", null, other.adminToken()).andExpect(status().isNotFound());
        send("PATCH", STAFF + "/" + id + "/status", Map.of("status", "ACTIVE"), other.adminToken())
                .andExpect(status().isNotFound());
        send("PUT", STAFF + "/registrations/" + id, Map.of("name", "Asha", "mobile", randomMobile(), "category", "MAID"),
                other.resident101Token()).andExpect(status().isNotFound());
        send("DELETE", STAFF + "/" + id + "/flats/" + other.flat101(), null, other.resident101Token())
                .andExpect(status().isNotFound());
        getWith(STAFF + "?approval=PENDING", other.adminToken()).andExpect(jsonPath("$.totalElements").value(0));
        getWith(STAFF + "/" + id, world.adminToken()).andExpect(jsonPath("$.approvalStatus").value("PENDING"));
    }

    @Test
    void aFlatHasLimitedOpenRegistrationsAndAResidentLimitedAddsADay() throws Exception {
        for (int i = 0; i < 5; i++) {
            register(world.resident101Token(), world.flat101(), "Helper Number", randomMobile(), "OTHER", null);
        }
        send("POST", STAFF + "/registrations", registration(world.flat101(), "Helper Number", randomMobile(), "OTHER", null),
                world.resident101Token()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STAFF_REGISTRATION_LIMIT"));

        // Ten people the society already knows link at once; the eleventh waits until tomorrow.
        List<String> known = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            String mobile = randomMobile();
            sendOk("POST", STAFF, Map.of("name", "Known Helper", "mobile", mobile, "category", "CLEANER"), world.adminToken());
            known.add(mobile);
        }
        for (int i = 0; i < 10; i++) {
            assertThat(register(world.resident102Token(), world.flat102(), "Known Helper", known.get(i), "CLEANER", null)
                    .get("outcome").asString()).isEqualTo("LINKED");
        }
        send("POST", STAFF + "/registrations", registration(world.flat102(), "Known Helper", known.get(10), "CLEANER", null),
                world.resident102Token()).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("STAFF_ADD_LIMIT"));
        clock.advance(Duration.ofHours(25));
        assertThat(register(accessToken(world.resident102Mobile()), world.flat102(), "Known Helper", known.get(10),
                "CLEANER", null).get("outcome").asString()).isEqualTo("LINKED");
    }

    @Test
    void theNewCategoriesAreOffered() throws Exception {
        JsonNode lookups = sendOk("GET", "/api/v1/config/lookups", null, world.resident101Token());
        List<String> codes = new ArrayList<>();
        lookups.get("staffCategories").forEach(c -> codes.add(c.get("code").asString()));
        assertThat(codes).containsExactly("MAID", "DRIVER", "COOK", "CLEANER", "BABYSITTER", "CARETAKER", "OTHER");
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode register(String token, Object flatId, String name, String mobile, String category, LocalDate since)
            throws Exception {
        return sendOk("POST", STAFF + "/registrations", registration(flatId, name, mobile, category, since), token);
    }

    private static Map<String, Object> registration(Object flatId, String name, String mobile, String category,
                                                    LocalDate since) {
        Map<String, Object> body = new HashMap<>(Map.of("flatId", flatId, "name", name, "mobile", mobile, "category", category));
        if (since != null) {
            body.put("workingSince", since.toString());
        }
        return body;
    }

    private ResultActions uploadPhoto(String id, String token) throws Exception {
        MockMultipartFile photo = new MockMultipartFile("photo", "helper.png", "image/png", PNG);
        return mvc.perform(multipart(STAFF + "/" + id + "/photo").file(photo).header("Authorization", "Bearer " + token));
    }

    private static List<String> flatIds(JsonNode staff) {
        List<String> ids = new ArrayList<>();
        staff.get("assignedFlats").forEach(f -> ids.add(f.get("id").asString()));
        return ids;
    }

    private List<JsonNode> notifications(String token) throws Exception {
        List<JsonNode> items = new ArrayList<>();
        sendOk("GET", "/api/v1/notifications?size=100", null, token).get("content").forEach(items::add);
        return items;
    }

    private List<String> titles(String token) throws Exception {
        return notifications(token).stream().map(n -> n.get("title").asString()).toList();
    }

    private List<String> auditActions(String staffId) {
        return jdbc.queryForList("SELECT action FROM audit_logs WHERE entity_id = ?::uuid ORDER BY occurred_at",
                String.class, staffId);
    }

    private JsonNode readTree(String json) {
        return objectMapper.readTree(json);
    }
}
