package com.mygateapp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.society.entity.SocietyMembership;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.World;
import com.mygateapp.users.enums.UserStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Configurable roles (V13) end to end: a staff member holding a template or custom role gets exactly that role's
 * permissions in their own society, through the real HTTP layer.
 */
class ConfigurableRolesIT extends IntegrationTest {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RolePermissionRegistry registry;

    World a;
    World b;

    @BeforeEach
    void societies() throws Exception {
        a = worlds().build("Roles A");
        b = worlds().build("Roles B");
    }

    @Test
    void treasurerGetsFinanceButNotAdministration() throws Exception {
        Staff treasurer = staff(a.societyId(), "TREASURER", "Tara Treasurer");

        JsonNode me = sendOk("GET", "/api/v1/users/me", null, treasurer.token());
        assertThat(me.get("role").asString()).isEqualTo("TREASURER");
        assertThat(texts(me.get("roles"))).containsExactly("TREASURER");
        assertThat(me.get("activeSocietyId").asString()).isEqualTo(a.societyId().toString());
        JsonNode membership = me.get("memberships").get(0);
        assertThat(membership.get("roleName").asString()).isEqualTo("Treasurer");
        assertThat(membership.get("roleType").asString()).isEqualTo("ADMIN");
        assertThat(me.get("platformPermissions").isEmpty()).isTrue();
        List<String> permissions = texts(me.get("societyPermissions").get(a.societyId().toString()));
        assertThat(permissions).contains("BILL_CREATE", "BILL_WAIVE", "PARKING_PAYMENT_MANAGE", "RESIDENT_VIEW")
                .doesNotContain("RESIDENT_CREATE", "NOTICE_CREATE", "GATE_MANAGE", "ROLE_MANAGE");

        // Allowed by the role.
        sendOk("GET", "/api/v1/residents", null, treasurer.token());
        sendOk("GET", "/api/v1/maintenance-bills", null, treasurer.token());
        sendOk("GET", "/api/v1/audit-logs", null, treasurer.token());
        assertThat(texts(sendOk("GET", "/api/v1/societies", null, treasurer.token()).get("content"), "id"))
                .containsExactly(a.societyId().toString());

        // Not allowed: administration outside finance.
        send("POST", "/api/v1/notices", Map.of("title", "Treasurer notice", "body", "x", "category", "GENERAL",
                "audience", "ALL", "publish", true), treasurer.token()).andExpect(status().isForbidden());
        send("POST", "/api/v1/towers", Map.of("code", "T9", "name", "Tower 9", "floorCount", 2), treasurer.token())
                .andExpect(status().isForbidden());
        send("POST", "/api/v1/gates", Map.of("name", "Side Gate", "gateType", "MAIN"), treasurer.token())
                .andExpect(status().isForbidden());
        send("GET", "/api/v1/guards", null, treasurer.token()).andExpect(status().isForbidden());
        send("POST", "/api/v1/residents", Map.of("name", "Someone", "mobile", randomMobile(), "flatId", a.flat201(),
                "occupancy", "OWNER"), treasurer.token()).andExpect(status().isForbidden());
        // Platform endpoints stay closed.
        send("GET", "/api/v1/platform/stats", null, treasurer.token()).andExpect(status().isForbidden());
    }

    @Test
    void staffRolesNeverReachAnotherSociety() throws Exception {
        Staff treasurer = staff(a.societyId(), "TREASURER", "Tara Treasurer");
        mvc.perform(get("/api/v1/residents").header("Authorization", "Bearer " + treasurer.token())
                        .header(AccessService.SOCIETY_HEADER, b.societyId().toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SOCIETY_ACCESS_DENIED"));
        send("GET", "/api/v1/societies/" + b.societyId(), null, treasurer.token()).andExpect(status().isNotFound());
    }

    @Test
    void readOnlyAdminCanViewButNotChange() throws Exception {
        Staff viewer = staff(a.societyId(), "READ_ONLY_ADMIN", "Vikas Viewer");

        sendOk("GET", "/api/v1/residents", null, viewer.token());
        sendOk("GET", "/api/v1/societies/" + a.societyId(), null, viewer.token());
        sendOk("GET", "/api/v1/audit-logs", null, viewer.token());

        send("PUT", "/api/v1/societies/" + a.societyId(), Map.of("name", "Renamed", "addressLine1", "1 MG Road",
                "city", "Pune", "state", "Maharashtra", "pinCode", "411001"), viewer.token())
                .andExpect(status().isForbidden());
        send("POST", "/api/v1/notices", Map.of("title", "Viewer notice", "body", "x", "category", "GENERAL",
                "audience", "ALL", "publish", true), viewer.token()).andExpect(status().isForbidden());
        send("POST", "/api/v1/maintenance-bills", Map.of("flatId", a.flat101(), "period", "2026-12-01",
                "dueDate", "2026-12-31", "lines", List.of(Map.of("label", "Maintenance", "amount", "1000"))),
                viewer.token()).andExpect(status().isForbidden());
        send("POST", "/api/v1/gates", Map.of("name", "Viewer Gate", "gateType", "MAIN"), viewer.token())
                .andExpect(status().isForbidden());
    }

    @Test
    void helpdeskManagerIsNotifiedAndCanBeAssignedComplaints() throws Exception {
        Staff helpdesk = staff(a.societyId(), "HELPDESK_MANAGER", "Hema Helpdesk");
        Staff treasurer = staff(a.societyId(), "TREASURER", "Tara Treasurer");

        String complaintId = sendOk("POST", "/api/v1/complaints", Map.of("category", "LIFT", "title", "Lift stuck",
                "description", "The lift has been stuck since morning.", "flatId", a.flat101()), a.resident101Token())
                .get("id").asString();

        // "New complaint" goes to everyone who works on or assigns complaints, not only Society Admins.
        assertThat(titles(helpdesk.token())).anyMatch(t -> t.startsWith("New complaint"));
        assertThat(titles(treasurer.token())).noneMatch(t -> t.startsWith("New complaint"));

        // The helpdesk manager handles complaints.
        sendOk("GET", "/api/v1/complaints/" + complaintId, null, helpdesk.token());
        sendOk("PUT", "/api/v1/complaints/" + complaintId, Map.of("assignedToUserId", helpdesk.userId()), a.adminToken());
        send("PUT", "/api/v1/complaints/" + complaintId, Map.of("assignedToUserId", treasurer.userId()), a.adminToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ASSIGNEE"));
    }

    @Test
    void residentWhoIsAlsoTreasurerKeepsTheResidentApp() throws Exception {
        data.membership(a.resident101UserId(), a.societyId(), "TREASURER", SocietyMembership.Status.ACTIVE);

        JsonNode me = sendOk("GET", "/api/v1/users/me", null, a.resident101Token());
        // The mobile app still sees a resident.
        assertThat(me.get("role").asString()).isEqualTo("RESIDENT");
        assertThat(me.get("resident").isNull()).isFalse();
        assertThat(texts(me.get("roles"))).containsExactlyInAnyOrder("RESIDENT", "TREASURER");
        assertThat(texts(me.get("societyPermissions").get(a.societyId().toString())))
                .contains("VISITOR_INVITE", "BILL_WAIVE");
        sendOk("GET", "/api/v1/audit-logs", null, a.resident101Token());
    }

    @Test
    void deactivatedRoleGrantsNothing() throws Exception {
        String code = customRole(a.societyId(), "SOCIETY_VIEW", "RESIDENT_VIEW");
        Staff member = staff(a.societyId(), code, "Custom Member");
        sendOk("GET", "/api/v1/residents", null, member.token());

        jdbc.update("UPDATE roles SET status = 'INACTIVE' WHERE code = ?", code);
        registry.reload();
        send("GET", "/api/v1/residents", null, member.token()).andExpect(status().isForbidden());
        JsonNode me = sendOk("GET", "/api/v1/users/me", null, member.token());
        assertThat(me.get("memberships").isEmpty()).isTrue();
        assertThat(me.get("societyPermissions").isEmpty()).isTrue();
    }

    @Test
    void staffRoleWithoutPermissionsIsRefusedEverywhere() throws Exception {
        Staff nobody = staff(a.societyId(), customRole(a.societyId()), "No Permissions");
        for (String url : List.of("/api/v1/residents", "/api/v1/guards", "/api/v1/gates", "/api/v1/towers",
                "/api/v1/flats", "/api/v1/audit-logs", "/api/v1/maintenance-bills", "/api/v1/complaints",
                "/api/v1/societies/" + a.societyId(), "/api/v1/societies/" + a.societyId() + "/admins",
                "/api/v1/admin/dashboard", "/api/v1/parking/reports/overview", "/api/v1/parking/allocations",
                "/api/v1/parking/permits", "/api/v1/reports/visitors", "/api/v1/vehicles", "/api/v1/amenity-bookings",
                "/api/v1/domestic-staff")) {
            send("GET", url, null, nobody.token()).andExpect(status().isForbidden());
        }
    }

    @Test
    void superAdminSeesPlatformPermissions() throws Exception {
        JsonNode me = sendOk("GET", "/api/v1/users/me", null, worlds().superAdminToken());
        assertThat(texts(me.get("platformPermissions"))).contains("PLATFORM_ROLE_MANAGE", "ROLE_ASSIGN", "SOCIETY_VIEW");
    }

    // ------------------------------------------------------------------ helpers

    private record Staff(UUID userId, String token) {
    }

    private Staff staff(UUID societyId, String roleCode, String name) throws Exception {
        String mobile = randomMobile();
        UUID userId = data.user(mobile, name, UserStatus.ACTIVE).getId();
        data.membership(userId, societyId, roleCode, SocietyMembership.Status.ACTIVE);
        return new Staff(userId, accessToken(mobile));
    }

    /** A custom (society) role holding exactly {@code permissions}. */
    private String customRole(UUID societyId, String... permissions) {
        String code = "C_" + Integer.toString(ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE), 36).toUpperCase();
        jdbc.update("""
                INSERT INTO roles (code, description, scope, name, category, base_type, society_id)
                VALUES (?, 'Test role', 'SOCIETY', ?, 'CUSTOM', 'ADMIN', ?)""", code, "Test " + code, societyId);
        for (String permission : permissions) {
            jdbc.update("INSERT INTO role_permissions (role_code, permission_code) VALUES (?, ?)", code, permission);
        }
        registry.reload();
        return code;
    }

    private List<String> titles(String token) throws Exception {
        return texts(sendOk("GET", "/api/v1/notifications", null, token).get("content"), "title");
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(n -> values.add(n.asString()));
        return values;
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(n -> values.add(n.get(field).asString()));
        return values;
    }
}
