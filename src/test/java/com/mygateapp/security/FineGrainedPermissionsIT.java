package com.mygateapp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.society.entity.SocietyMembership;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.MutableClock;
import com.mygateapp.support.World;
import com.mygateapp.users.enums.UserStatus;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * Fine-grained permissions (V15) through the HTTP layer: every operation needs its own permission, read-only staff
 * change nothing (not even through the residents' paths), and financial approvals stay with the approvers.
 */
class FineGrainedPermissionsIT extends IntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final byte[] PDF = "%PDF-1.4\n% circular\n".getBytes(StandardCharsets.US_ASCII);
    private static final Map<String, Object> DRAFT = Map.of("title", "Water tank cleaning",
            "body", "No water supply on Sunday from 10 to 2.", "category", "MAINTENANCE", "audience", "ALL", "publish", false);

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RolePermissionRegistry registry;

    @Autowired
    MutableClock clock;

    World w;
    LocalDate today;

    @BeforeEach
    void world() throws Exception {
        w = worlds().build("Fine Grained");
        today = clock.instant().atZone(IST).toLocalDate();
    }

    @Test
    void readOnlyAdminSeesEveryModuleButChangesNothing() throws Exception {
        Staff viewer = staff("READ_ONLY_ADMIN", "Vikas Viewer");
        String complaintId = complaint();
        String billId = bill(w.flat101(), w.adminToken()).get("id").asString();

        // Modules that used to have a "manage everything" code only are readable now.
        assertThat(ids(sendOk("GET", "/api/v1/complaints", null, viewer.token()))).contains(complaintId);
        sendOk("GET", "/api/v1/complaints/" + complaintId, null, viewer.token());
        assertThat(ids(sendOk("GET", "/api/v1/maintenance-bills", null, viewer.token()))).contains(billId);
        sendOk("GET", "/api/v1/maintenance-bills/" + billId, null, viewer.token());
        assertThat(ids(sendOk("GET", "/api/v1/guards", null, viewer.token()))).contains(w.guardId().toString());
        sendOk("GET", "/api/v1/vehicles", null, viewer.token());
        sendOk("GET", "/api/v1/amenity-bookings", null, viewer.token());

        // Nothing changes, also not through the paths residents use for their own complaints.
        refused(send("PATCH", "/api/v1/complaints/" + complaintId + "/status", Map.of("status", "IN_PROGRESS"),
                viewer.token()), 403);
        refused(send("POST", "/api/v1/complaints/" + complaintId + "/comments", Map.of("body", "Looking into it"),
                viewer.token()), 403);
        refused(send("PUT", "/api/v1/complaints/" + complaintId, Map.of("title", "Changed by a viewer"),
                viewer.token()), 403);
        refused(send("POST", "/api/v1/maintenance-bills/" + billId + "/payments", Map.of("amount", "100", "method", "UPI"),
                viewer.token()), 403);
        refused(send("POST", "/api/v1/maintenance-bills/" + billId + "/waive", Map.of(), viewer.token()), 403);
        refused(send("POST", "/api/v1/guards/" + w.guardId() + "/assignments", Map.of("gateId", w.gateId()),
                viewer.token()), 403);
        refused(send("POST", "/api/v1/notices", DRAFT, viewer.token()), 403);
        assertThat(sendOk("GET", "/api/v1/complaints/" + complaintId, null, w.resident101Token()).get("status").asString())
                .isEqualTo("OPEN");
    }

    @Test
    void accountantKeepsTheBooksButOnlyTheTreasurerWaives() throws Exception {
        Staff accountant = staff("ACCOUNTANT", "Asha Accountant");
        Staff treasurer = staff("TREASURER", "Tara Treasurer");

        String billId = bill(w.flat101(), accountant.token()).get("id").asString();
        JsonNode partial = sendOk("POST", "/api/v1/maintenance-bills/" + billId + "/payments",
                Map.of("amount", "1000", "method", "UPI"), accountant.token());
        assertThat(partial.get("status").asString()).isEqualTo("PARTIALLY_PAID");

        refused(send("POST", "/api/v1/maintenance-bills/" + billId + "/waive", Map.of("note", "Hardship"),
                accountant.token()), 403);
        JsonNode waived = sendOk("POST", "/api/v1/maintenance-bills/" + billId + "/waive", Map.of("note", "Hardship"),
                treasurer.token());
        assertThat(waived.get("status").asString()).isEqualTo("WAIVED");
    }

    @Test
    void assigningAndWorkingOnComplaintsAreSeparatePermissions() throws Exception {
        Staff dispatcher = staff(customRole("COMPLAINT_VIEW", "COMPLAINT_ASSIGN"), "Dina Dispatcher");
        Staff agent = staff(customRole("COMPLAINT_VIEW", "COMPLAINT_EDIT"), "Arun Agent");
        Staff viewer = staff(customRole("COMPLAINT_VIEW"), "Varun Viewer");
        String id = complaint();
        String url = "/api/v1/complaints/" + id;

        // Everyone who acts on complaints hears about a new one; people who only look do not.
        assertThat(titles(dispatcher.token())).anyMatch(t -> t.startsWith("New complaint"));
        assertThat(titles(agent.token())).anyMatch(t -> t.startsWith("New complaint"));
        assertThat(titles(viewer.token())).noneMatch(t -> t.startsWith("New complaint"));

        // The dispatcher assigns, and only to someone who can work on complaints.
        List<String> assignees = texts(sendOk("GET", "/api/v1/complaints/assignees", null, dispatcher.token()), "id");
        assertThat(assignees).contains(agent.userId().toString())
                .doesNotContain(viewer.userId().toString(), dispatcher.userId().toString());
        refused(send("GET", "/api/v1/complaints/assignees", null, agent.token()), 403);
        send("PUT", url, Map.of("assignedToUserId", viewer.userId()), dispatcher.token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ASSIGNEE"));
        JsonNode assigned = sendOk("PUT", url, Map.of("assignedToUserId", agent.userId()), dispatcher.token());
        assertThat(assigned.get("assignedTo").get("id").asString()).isEqualTo(agent.userId().toString());
        refused(send("PATCH", url + "/status", Map.of("status", "IN_PROGRESS"), dispatcher.token()), 403);
        refused(send("PUT", url, Map.of("adminRemarks", "Urgent"), dispatcher.token()), 403);

        // The agent works on it, but does not hand it on.
        sendOk("PATCH", url + "/status", Map.of("status", "IN_PROGRESS", "remarks", "Technician called"), agent.token());
        JsonNode note = sendOk("POST", url + "/comments", Map.of("body", "Lift company informed", "internal", true),
                agent.token());
        assertThat(note.get("internal").asBoolean()).isTrue();
        refused(send("PUT", url, Map.of("assignedToUserId", agent.userId()), agent.token()), 403);

        // Staff who see complaints see internal notes; the resident does not.
        assertThat(sendOk("GET", url, null, viewer.token()).get("comments")).hasSize(1);
        assertThat(sendOk("GET", url, null, w.resident101Token()).get("comments")).isEmpty();
    }

    @Test
    void writingANoticeIsNotPublishingIt() throws Exception {
        Staff writer = staff(customRole("NOTICE_READ", "NOTICE_CREATE"), "Wasim Writer");
        Staff publisher = staff(customRole("NOTICE_READ", "NOTICE_PUBLISH"), "Pooja Publisher");

        Map<String, Object> publishNow = new HashMap<>(DRAFT);
        publishNow.put("publish", true);
        refused(send("POST", "/api/v1/notices", publishNow, writer.token()), 403);
        String draft = sendOk("POST", "/api/v1/notices", DRAFT, writer.token()).get("id").asString();

        // Attaching a file to one's own draft is part of writing it; other notices need NOTICE_EDIT.
        attach(draft, writer.token()).andExpect(status().isOk());
        String adminDraft = sendOk("POST", "/api/v1/notices", DRAFT, w.adminToken()).get("id").asString();
        attach(adminDraft, writer.token()).andExpect(status().isForbidden());
        refused(send("PUT", "/api/v1/notices/" + draft, DRAFT, writer.token()), 403);
        refused(send("POST", "/api/v1/notices/" + draft + "/publish", null, writer.token()), 403);
        refused(send("DELETE", "/api/v1/notices/" + draft, null, writer.token()), 403);

        // Drafts are visible to the people who work on notices, not to residents.
        assertThat(ids(sendOk("GET", "/api/v1/notices?includeDrafts=true", null, writer.token()))).contains(draft);
        assertThat(ids(sendOk("GET", "/api/v1/notices", null, w.resident101Token()))).doesNotContain(draft);

        JsonNode published = sendOk("POST", "/api/v1/notices/" + draft + "/publish", null, publisher.token());
        assertThat(published.get("status").asString()).isEqualTo("PUBLISHED");
        assertThat(ids(sendOk("GET", "/api/v1/notices", null, w.resident101Token()))).contains(draft);
    }

    @Test
    void joiningRequestsGoToTheApprovers() throws Exception {
        Staff approver = staff(customRole("RESIDENT_VIEW", "RESIDENT_APPROVE"), "Anita Approver");
        Staff clerk = staff(customRole("RESIDENT_VIEW", "RESIDENT_CREATE", "RESIDENT_EDIT"), "Charu Clerk");

        // The owner of A-101 adds a tenant: it waits for someone who may approve it.
        JsonNode request = sendOk("POST", "/api/v1/residents", Map.of("name", "Tina Tenant", "mobile", randomMobile(),
                "flatId", w.flat101(), "occupancy", "TENANT"), w.resident101Token());
        String id = request.get("id").asString();
        assertThat(request.get("status").asString()).isEqualTo("PENDING");
        assertThat(titles(approver.token())).contains("New resident request");
        assertThat(titles(clerk.token())).doesNotContain("New resident request");

        refused(send("POST", "/api/v1/residents/" + id + "/approve", null, clerk.token()), 403);
        assertThat(sendOk("POST", "/api/v1/residents/" + id + "/approve", null, approver.token()).get("status").asString())
                .isEqualTo("ACTIVE");

        // Ending a residency is a delete: neither of them may do it.
        refused(send("POST", "/api/v1/residents/" + id + "/end", Map.of(), approver.token()), 403);
        refused(send("POST", "/api/v1/residents/" + id + "/end", Map.of(), clerk.token()), 403);
        sendOk("PUT", "/api/v1/residents/" + id, Map.of("name", "Tina Tenant Rao"), clerk.token());
        refused(send("PUT", "/api/v1/residents/" + id, Map.of("name", "Tina T"), approver.token()), 403);

        // The clerk adds residents for the office: no approval round.
        JsonNode added = sendOk("POST", "/api/v1/residents", Map.of("name", "Kiran Owner", "mobile", randomMobile(),
                "flatId", w.flat201(), "occupancy", "OWNER"), clerk.token());
        assertThat(added.get("status").asString()).isEqualTo("ACTIVE");
    }

    @Test
    void vehiclesRegisteredByTheOfficeStillNeedAnApprover() throws Exception {
        Staff clerk = staff(customRole("VEHICLE_VIEW", "VEHICLE_CREATE", "VEHICLE_EDIT"), "Vijay Vehicles");

        JsonNode van = sendOk("POST", "/api/v1/vehicles", Map.of("registrationNumber", "MH12SO4321", "vehicleType", "CAR",
                "category", "SERVICE", "ownerName", "Lift maintenance"), clerk.token());
        String vanId = van.get("id").asString();
        assertThat(van.get("registration").get("status").asString()).isEqualTo("PENDING");
        refused(send("POST", "/api/v1/vehicles/" + vanId + "/approve", Map.of(), clerk.token()), 403);
        assertThat(sendOk("POST", "/api/v1/vehicles/" + vanId + "/approve", Map.of(), w.adminToken())
                .get("registration").get("status").asString()).isEqualTo("APPROVED");

        // The admin may approve, so their registration is approved at once ...
        JsonNode car = sendOk("POST", "/api/v1/vehicles", Map.of("registrationNumber", "MH12SO5678", "vehicleType", "CAR",
                "category", "SERVICE", "ownerName", "Security van"), w.adminToken());
        assertThat(car.get("registration").get("status").asString()).isEqualTo("APPROVED");
        // ... and a new number entered by someone who may not approve goes back for approval.
        JsonNode renumbered = sendOk("PATCH", "/api/v1/vehicles/" + car.get("id").asString(),
                Map.of("registrationNumber", "MH12SO5679"), clerk.token());
        assertThat(renumbered.get("registration").get("status").asString()).isEqualTo("PENDING");
    }

    @Test
    void guardsCanBeSeenRecruitedAndPostedSeparately() throws Exception {
        Staff supervisor = staff(customRole("GUARD_VIEW", "GUARD_ASSIGN"), "Suresh Supervisor");
        Staff recruiter = staff(customRole("GUARD_VIEW", "GUARD_CREATE"), "Rekha Recruiter");

        sendOk("GET", "/api/v1/guards", null, supervisor.token());
        refused(send("POST", "/api/v1/guards", Map.of("name", "Mohan Singh", "mobile", randomMobile(), "gateId", w.gateId()),
                recruiter.token()), 403);
        String guardId = sendOk("POST", "/api/v1/guards", Map.of("name", "Mohan Singh", "mobile", randomMobile()),
                recruiter.token()).get("id").asString();

        refused(send("POST", "/api/v1/guards/" + guardId + "/assignments", Map.of("gateId", w.gateId()),
                recruiter.token()), 403);
        sendOk("POST", "/api/v1/guards/" + guardId + "/assignments", Map.of("gateId", w.gateId(), "shiftName", "Night shift",
                "shiftStart", "20:00", "shiftEnd", "08:00"), supervisor.token());
        refused(send("PATCH", "/api/v1/guards/" + guardId + "/status", Map.of("status", "INACTIVE"), supervisor.token()), 403);
    }

    @Test
    void approvingBookingsIsNotSettingUpAmenities() throws Exception {
        Staff desk = staff(customRole("AMENITY_VIEW", "AMENITY_APPROVE"), "Bina Bookings");
        Staff facility = staff(customRole("AMENITY_MANAGE"), "Farhan Facilities");

        String hall = sendOk("POST", "/api/v1/amenities", clubhouse(), facility.token()).get("id").asString();
        refused(send("POST", "/api/v1/amenities", clubhouse(), desk.token()), 403);

        LocalDate tomorrow = today.plusDays(1);
        String booking = sendOk("POST", "/api/v1/amenity-bookings", Map.of("amenityId", hall, "flatId", w.flat101(),
                "startsAt", tomorrow.atTime(12, 0).atZone(IST).toInstant().toString(),
                "endsAt", tomorrow.atTime(15, 0).atZone(IST).toInstant().toString(), "guests", 20),
                w.resident101Token()).get("id").asString();

        refused(send("POST", "/api/v1/amenity-bookings/" + booking + "/approve", null, facility.token()), 403);
        assertThat(ids(sendOk("GET", "/api/v1/amenity-bookings", null, desk.token()))).contains(booking);
        assertThat(sendOk("POST", "/api/v1/amenity-bookings/" + booking + "/approve", null, desk.token())
                .get("status").asString()).isEqualTo("CONFIRMED");
    }

    // ------------------------------------------------------------------ helpers

    private record Staff(UUID userId, String token) {
    }

    private Staff staff(String roleCode, String name) throws Exception {
        String mobile = randomMobile();
        UUID userId = data.user(mobile, name, UserStatus.ACTIVE).getId();
        data.membership(userId, w.societyId(), roleCode, SocietyMembership.Status.ACTIVE);
        return new Staff(userId, accessToken(mobile));
    }

    /** A custom role of the world's society holding exactly {@code permissions}. */
    private String customRole(String... permissions) {
        String code = "C_" + Integer.toString(ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE), 36).toUpperCase();
        jdbc.update("""
                INSERT INTO roles (code, description, scope, name, category, base_type, society_id)
                VALUES (?, 'Test role', 'SOCIETY', ?, 'CUSTOM', 'ADMIN', ?)""", code, "Test " + code, w.societyId());
        for (String permission : permissions) {
            jdbc.update("INSERT INTO role_permissions (role_code, permission_code) VALUES (?, ?)", code, permission);
        }
        registry.reload();
        return code;
    }

    private String complaint() throws Exception {
        return sendOk("POST", "/api/v1/complaints", Map.of("category", "LIFT", "title", "Lift stuck",
                "description", "The lift has been stuck since morning.", "flatId", w.flat101()), w.resident101Token())
                .get("id").asString();
    }

    private JsonNode bill(UUID flatId, String token) throws Exception {
        LocalDate period = today.withDayOfMonth(1);
        return sendOk("POST", "/api/v1/maintenance-bills", Map.of("flatId", flatId, "period", period.toString(),
                "dueDate", today.plusDays(10).toString(), "lines", List.of(Map.of("label", "Maintenance", "amount", "4500"))),
                token);
    }

    private static Map<String, Object> clubhouse() {
        Map<String, Object> request = new HashMap<>();
        request.put("name", "Clubhouse hall");
        request.put("opensAt", "09:00");
        request.put("closesAt", "21:00");
        request.put("slotMinutes", 180);
        request.put("maxGuests", 60);
        request.put("maxAdvanceDays", 30);
        request.put("requiresApproval", true);
        request.put("cancelCutoffMinutes", 1440);
        return request;
    }

    private ResultActions attach(String noticeId, String token) throws Exception {
        return mvc.perform(multipart("/api/v1/notices/" + noticeId + "/attachments")
                .file(new MockMultipartFile("file", "circular.pdf", "application/pdf", PDF))
                .header("Authorization", "Bearer " + token));
    }

    private static void refused(ResultActions result, int expectedStatus) throws Exception {
        result.andExpect(status().is(expectedStatus));
    }

    private List<String> titles(String token) throws Exception {
        return texts(sendOk("GET", "/api/v1/notifications?size=50", null, token).get("content"), "title");
    }

    private static List<String> ids(JsonNode page) {
        return texts(page.get("content"), "id");
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(n -> values.add(n.get(field).asString()));
        return values;
    }
}
