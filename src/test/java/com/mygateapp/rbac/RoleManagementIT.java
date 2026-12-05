package com.mygateapp.rbac;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.society.entity.SocietyMembership;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.World;
import com.mygateapp.users.enums.UserStatus;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * Role management API (configurable roles, phase 4) through the real HTTP layer: custom roles stay inside their
 * society, nobody hands out more than they hold, templates belong to the platform, only staff roles are given out, and
 * a society always keeps a Society Admin.
 */
class RoleManagementIT extends IntegrationTest {

    private static final Map<String, Object> NOTICE = Map.of("title", "Lift maintenance",
            "body", "Lift B is closed on Sunday morning.", "category", "EVENT", "audience", "ALL", "publish", false);

    World a;
    World b;

    @BeforeEach
    void societies() throws Exception {
        a = worlds().build("Roles API A");
        b = worlds().build("Roles API B");
    }

    @Test
    void customRolesBelongToTheirSociety() throws Exception {
        JsonNode role = createRole(a.adminToken(), "Gym Committee", "SOCIETY_VIEW", "AMENITY_MANAGE");
        String code = role.get("code").asString();
        assertThat(code).startsWith("CR_");
        assertThat(role.get("custom").asBoolean()).isTrue();
        assertThat(role.get("system").asBoolean()).isFalse();
        assertThat(role.get("type").asString()).isEqualTo("ADMIN");
        assertThat(role.get("category").asString()).isEqualTo("CUSTOM");
        assertThat(role.get("societyId").asString()).isEqualTo(a.societyId().toString());
        assertThat(texts(role.get("permissions"))).containsExactly("AMENITY_MANAGE", "SOCIETY_VIEW");
        assertThat(role.get("memberCount").asLong()).isZero();
        assertThat(role.get("can").get("edit").asBoolean()).isTrue();
        assertThat(role.get("can").get("delete").asBoolean()).isTrue();
        assertThat(role.get("can").get("assign").asBoolean()).isTrue();

        // Templates first, then the society's own roles; the platform role is not a society role.
        List<String> listed = texts(sendOk("GET", "/api/v1/roles", null, a.adminToken()), "code");
        assertThat(listed).contains("SOCIETY_ADMIN", "RESIDENT", "GUARD", "TREASURER", "READ_ONLY_ADMIN", code)
                .doesNotContain("SUPER_ADMIN");
        assertThat(listed.indexOf(code)).isGreaterThan(listed.indexOf("READ_ONLY_ADMIN"));
        assertThat(texts(sendOk("GET", "/api/v1/roles?type=GUARD", null, a.adminToken()), "code")).containsExactly("GUARD");

        // Names are unique next to the templates and the society's other roles.
        expect(send("POST", "/api/v1/roles", Map.of("name", "gym   COMMITTEE", "permissions", List.of()), a.adminToken()),
                409, "ROLE_NAME_TAKEN");
        expect(send("POST", "/api/v1/roles", Map.of("name", "Treasurer", "permissions", List.of()), a.adminToken()),
                409, "ROLE_NAME_TAKEN");

        // Another society does not see it at all, and may use the same name.
        assertThat(texts(sendOk("GET", "/api/v1/roles", null, b.adminToken()), "code")).doesNotContain(code);
        expect(send("GET", "/api/v1/roles/" + code, null, b.adminToken()), 404, "ROLE_NOT_FOUND");
        expect(send("PUT", "/api/v1/roles/" + code, Map.of("name", "Taken over", "permissions", List.of()), b.adminToken()),
                404, "ROLE_NOT_FOUND");
        expect(send("PATCH", "/api/v1/roles/" + code + "/status", Map.of("status", "INACTIVE"), b.adminToken()),
                404, "ROLE_NOT_FOUND");
        expect(send("DELETE", "/api/v1/roles/" + code, null, b.adminToken()), 404, "ROLE_NOT_FOUND");
        expect(send("GET", "/api/v1/roles/" + code + "/members", null, b.adminToken()), 404, "ROLE_NOT_FOUND");
        expect(send("POST", "/api/v1/roles/" + code + "/members", Map.of("userId", b.resident101UserId()), b.adminToken()),
                404, "ROLE_NOT_FOUND");
        createRole(b.adminToken(), "Gym Committee", "SOCIETY_VIEW");

        // Platform view: every template, no society's custom roles; with a society: that society's roles.
        String superToken = worlds().superAdminToken();
        assertThat(texts(sendOk("GET", "/api/v1/roles", null, superToken), "code"))
                .contains("SUPER_ADMIN", "TREASURER").doesNotContain(code);
        assertThat(texts(sendOk("GET", "/api/v1/roles?societyId=" + a.societyId(), null, superToken), "code"))
                .contains(code).doesNotContain("SUPER_ADMIN");
    }

    @Test
    void customRoleGivesExactlyItsPermissionsUntilChanged() throws Exception {
        String code = createRole(a.adminToken(), "Resident Desk", "SOCIETY_VIEW", "RESIDENT_VIEW").get("code").asString();
        String mobile = randomMobile();
        JsonNode member = sendOk("POST", "/api/v1/roles/" + code + "/members",
                Map.of("name", "Dev Desk", "mobile", mobile), a.adminToken());
        assertThat(member.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(member.get("since").isNull()).isFalse();
        UUID deskId = UUID.fromString(member.get("userId").asString());
        String desk = accessToken(mobile);

        JsonNode me = sendOk("GET", "/api/v1/users/me", null, desk);
        assertThat(me.get("role").asString()).isEqualTo(code);
        assertThat(texts(me.get("societyPermissions").get(a.societyId().toString())))
                .containsExactlyInAnyOrder("SOCIETY_VIEW", "RESIDENT_VIEW");
        sendOk("GET", "/api/v1/residents", null, desk);
        send("POST", "/api/v1/notices", NOTICE, desk).andExpect(status().isForbidden());

        assertThat(texts(sendOk("GET", "/api/v1/roles/" + code + "/members", null, a.adminToken()).get("content"), "userId"))
                .containsExactly(deskId.toString());
        JsonNode current = sendOk("GET", "/api/v1/roles/" + code, null, a.adminToken());
        assertThat(current.get("memberCount").asLong()).isEqualTo(1);

        // Edited permissions apply to the member's next request.
        long version = current.get("version").asLong();
        JsonNode updated = sendOk("PUT", "/api/v1/roles/" + code, Map.of("name", "Resident & Notice Desk",
                "permissions", List.of("SOCIETY_VIEW", "RESIDENT_VIEW", "NOTICE_CREATE"), "version", version), a.adminToken());
        assertThat(updated.get("name").asString()).isEqualTo("Resident & Notice Desk");
        assertThat(updated.get("version").asLong()).isEqualTo(version + 1);
        sendOk("POST", "/api/v1/notices", NOTICE, desk);
        expect(send("PUT", "/api/v1/roles/" + code, Map.of("name", "Stale", "permissions", List.of(), "version", version),
                a.adminToken()), 409, "CONCURRENT_UPDATE");

        // An inactive role grants nothing.
        sendOk("PATCH", "/api/v1/roles/" + code + "/status", Map.of("status", "INACTIVE"), a.adminToken());
        send("GET", "/api/v1/residents", null, desk).andExpect(status().isForbidden());
        sendOk("PATCH", "/api/v1/roles/" + code + "/status", Map.of("status", "ACTIVE"), a.adminToken());
        sendOk("GET", "/api/v1/residents", null, desk);

        // Deleted only once nobody holds it.
        expect(send("DELETE", "/api/v1/roles/" + code, null, a.adminToken()), 409, "ROLE_IN_USE");
        send("DELETE", "/api/v1/roles/" + code + "/members/" + deskId, null, a.adminToken()).andExpect(status().isNoContent());
        send("GET", "/api/v1/residents", null, desk).andExpect(status().isForbidden());
        send("DELETE", "/api/v1/roles/" + code, null, a.adminToken()).andExpect(status().isNoContent());
        expect(send("GET", "/api/v1/roles/" + code, null, a.adminToken()), 404, "ROLE_NOT_FOUND");

        // Every step is in the society's audit log.
        assertThat(texts(sendOk("GET", "/api/v1/audit-logs?entityType=ROLE&size=50", null, a.adminToken()).get("content"),
                "action")).contains("ROLE_CREATED", "ROLE_UPDATED", "ROLE_STATUS_CHANGED", "ROLE_DELETED");
        assertThat(texts(sendOk("GET", "/api/v1/audit-logs?entityType=USER&entityId=" + deskId, null, a.adminToken())
                .get("content"), "action")).contains("ROLE_ASSIGNED", "ROLE_REMOVED");
    }

    @Test
    void nobodyHandsOutPermissionsTheyDoNotHold() throws Exception {
        String deskRole = createRole(a.adminToken(), "Role Desk", "SOCIETY_VIEW", "RESIDENT_VIEW", "ROLE_VIEW",
                "ROLE_MANAGE", "ROLE_ASSIGN").get("code").asString();
        Person manager = giveNew(a, deskRole, "Mira Manager");

        // Within the manager's own permissions: allowed.
        String viewer = createRole(manager.token(), "Resident Viewer", "RESIDENT_VIEW").get("code").asString();
        sendOk("POST", "/api/v1/roles/" + viewer + "/members", Map.of("userId", a.resident101UserId()), manager.token());
        assertThat(sendOk("GET", "/api/v1/roles/" + viewer, null, manager.token()).get("can").get("assign").asBoolean())
                .isTrue();

        // Beyond them: refused, whichever way it is tried.
        expect(send("POST", "/api/v1/roles", Map.of("name", "Money", "permissions", List.of("BILL_WAIVE")),
                manager.token()), 403, "ROLE_ESCALATION");
        expect(send("PUT", "/api/v1/roles/" + viewer, Map.of("name", "Resident Viewer",
                "permissions", List.of("RESIDENT_VIEW", "RESIDENT_APPROVE")), manager.token()), 403, "ROLE_ESCALATION");
        expect(send("POST", "/api/v1/roles/TREASURER/duplicate", Map.of("name", "My Treasurer"), manager.token()),
                403, "ROLE_ESCALATION");
        expect(send("POST", "/api/v1/roles/TREASURER/members", Map.of("userId", a.resident101UserId()), manager.token()),
                403, "ROLE_ESCALATION");
        JsonNode treasurer = sendOk("GET", "/api/v1/roles/TREASURER", null, manager.token());
        assertThat(treasurer.get("can").get("assign").asBoolean()).isFalse();
        assertThat(treasurer.get("can").get("duplicate").asBoolean()).isFalse();

        // Nobody changes their own roles or a role they hold.
        expect(send("PUT", "/api/v1/roles/" + deskRole, Map.of("name", "Role Desk", "permissions", List.of("SOCIETY_VIEW")),
                manager.token()), 403, "ROLE_SELF_CHANGE");
        expect(send("PATCH", "/api/v1/roles/" + deskRole + "/status", Map.of("status", "INACTIVE"), manager.token()),
                403, "ROLE_SELF_CHANGE");
        expect(send("PUT", "/api/v1/users/" + manager.userId() + "/roles", Map.of("roles", List.of()), manager.token()),
                403, "ROLE_SELF_CHANGE");
        expect(send("DELETE", "/api/v1/roles/" + deskRole + "/members/" + manager.userId(), null, manager.token()),
                403, "ROLE_SELF_CHANGE");

        // Platform and app permissions never go on a staff role.
        for (String permission : List.of("PLATFORM_ADMIN_MANAGE", "VISITOR_INVITE", "GATE_VISITOR_OPERATE", "EMERGENCY_RESPOND")) {
            expect(send("POST", "/api/v1/roles", Map.of("name", "Bad " + permission, "permissions", List.of(permission)),
                    a.adminToken()), 400, "PERMISSION_NOT_ALLOWED");
        }
        expect(send("POST", "/api/v1/roles", Map.of("name", "Unknown", "permissions", List.of("NOT_A_PERMISSION")),
                a.adminToken()), 400, "PERMISSION_NOT_FOUND");
    }

    @Test
    void templatesBelongToThePlatform() throws Exception {
        expect(send("PUT", "/api/v1/roles/TREASURER", Map.of("name", "Treasurer", "permissions", List.of("SOCIETY_VIEW")),
                a.adminToken()), 403, "ROLE_READ_ONLY");
        expect(send("PATCH", "/api/v1/roles/TREASURER/status", Map.of("status", "INACTIVE"), a.adminToken()),
                403, "ROLE_READ_ONLY");
        expect(send("DELETE", "/api/v1/roles/TREASURER", null, a.adminToken()), 403, "ROLE_READ_ONLY");
        JsonNode template = sendOk("GET", "/api/v1/roles/TREASURER", null, a.adminToken());
        assertThat(template.get("system").asBoolean()).isTrue();
        assertThat(template.get("can").get("edit").asBoolean()).isFalse();
        assertThat(template.get("can").get("duplicate").asBoolean()).isTrue();
        assertThat(template.get("can").get("assign").asBoolean()).isTrue();

        // A society makes its own version instead.
        JsonNode copy = sendOk("POST", "/api/v1/roles/TREASURER/duplicate", Map.of("name", "Treasurer (no rates)"),
                a.adminToken());
        assertThat(texts(copy.get("permissions"))).containsExactlyInAnyOrderElementsOf(texts(template.get("permissions")));
        assertThat(copy.get("description").asString()).isEqualTo(template.get("description").asString());
        List<String> fewer = new ArrayList<>(texts(copy.get("permissions")));
        fewer.remove("PARKING_RATE_MANAGE");
        JsonNode edited = sendOk("PUT", "/api/v1/roles/" + copy.get("code").asString(),
                Map.of("name", "Treasurer (no rates)", "permissions", fewer), a.adminToken());
        assertThat(texts(edited.get("permissions"))).doesNotContain("PARKING_RATE_MANAGE").contains("BILL_WAIVE");

        // Built-in roles cannot be changed, not even by the platform.
        String superToken = worlds().superAdminToken();
        for (String builtIn : List.of("SOCIETY_ADMIN", "RESIDENT", "GUARD", "SUPER_ADMIN")) {
            expect(send("PUT", "/api/v1/roles/" + builtIn, Map.of("name", "Changed", "permissions", List.of()), superToken),
                    403, "ROLE_READ_ONLY");
        }

        // The platform edits a template for every society at once.
        Person utility = person(a.societyId(), "UTILITY_MANAGER", "Uday Utility");
        sendOk("POST", "/api/v1/notices", NOTICE, utility.token());
        JsonNode original = sendOk("GET", "/api/v1/roles/UTILITY_MANAGER", null, superToken);
        assertThat(original.get("can").get("edit").asBoolean()).isTrue();
        List<String> originalPermissions = texts(original.get("permissions"));
        try {
            List<String> withoutNotices = new ArrayList<>(originalPermissions);
            withoutNotices.remove("NOTICE_CREATE");
            JsonNode changed = sendOk("PUT", "/api/v1/roles/UTILITY_MANAGER", Map.of("name", original.get("name").asString(),
                    "description", original.get("description").asString(), "permissions", withoutNotices), superToken);
            assertThat(texts(changed.get("permissions"))).doesNotContain("NOTICE_CREATE");
            send("POST", "/api/v1/notices", NOTICE, utility.token()).andExpect(status().isForbidden());
            assertThat(texts(sendOk("GET", "/api/v1/audit-logs?entityType=ROLE&action=ROLE_UPDATED&size=100", null,
                    superToken).get("content"), "entityId")).contains(original.get("id").asString());
        } finally {
            sendOk("PUT", "/api/v1/roles/UTILITY_MANAGER", Map.of("name", original.get("name").asString(),
                    "description", original.get("description").asString(), "permissions", originalPermissions), superToken);
        }
        sendOk("POST", "/api/v1/notices", NOTICE, utility.token());
    }

    @Test
    void onlyStaffRolesAreHandedOut() throws Exception {
        for (String code : List.of("RESIDENT", "GUARD", "SOCIETY_ADMIN")) {
            expect(send("POST", "/api/v1/roles/" + code + "/members", Map.of("userId", a.resident101UserId()),
                    a.adminToken()), 400, "ROLE_NOT_ASSIGNABLE");
        }
        expect(send("POST", "/api/v1/roles/SUPER_ADMIN/members", Map.of("userId", a.resident101UserId()), a.adminToken()),
                404, "ROLE_NOT_FOUND");
        expect(send("POST", "/api/v1/roles/TREASURER/members", Map.of("userId", userId(a.adminToken())), a.adminToken()),
                403, "ROLE_SELF_CHANGE");
        // People of other societies are not found; new people are added by mobile number.
        expect(send("POST", "/api/v1/roles/TREASURER/members", Map.of("userId", userId(b.resident101Token())),
                a.adminToken()), 404, "USER_NOT_FOUND");
        expect(send("POST", "/api/v1/roles/TREASURER/members", Map.of("name", "Nobody"), a.adminToken()),
                400, "VALIDATION_FAILED");

        String seasonal = createRole(a.adminToken(), "Seasonal Help", "SOCIETY_VIEW").get("code").asString();
        sendOk("PATCH", "/api/v1/roles/" + seasonal + "/status", Map.of("status", "INACTIVE"), a.adminToken());
        expect(send("POST", "/api/v1/roles/" + seasonal + "/members", Map.of("userId", a.resident101UserId()),
                a.adminToken()), 400, "ROLE_NOT_ASSIGNABLE");

        // Staff without the role permissions see nothing and give nothing.
        Person treasurer = person(a.societyId(), "TREASURER", "Tara Treasurer");
        expect(send("GET", "/api/v1/roles", null, treasurer.token()), 403, "ACCESS_DENIED");
        expect(send("GET", "/api/v1/permissions", null, treasurer.token()), 403, "ACCESS_DENIED");
        expect(send("GET", "/api/v1/staff-members", null, treasurer.token()), 403, "ACCESS_DENIED");
        expect(send("POST", "/api/v1/roles/HELPDESK_MANAGER/members", Map.of("userId", a.resident101UserId()),
                treasurer.token()), 403, "ACCESS_DENIED");
        // Residents and guards never reach the role screens.
        send("GET", "/api/v1/roles", null, a.resident101Token()).andExpect(status().isForbidden());
        send("GET", "/api/v1/roles", null, a.guardToken()).andExpect(status().isForbidden());
    }

    @Test
    void societyAlwaysKeepsAnAdmin() throws Exception {
        String superToken = worlds().superAdminToken();
        String inA = "?societyId=" + a.societyId();
        UUID firstAdmin = userId(a.adminToken());
        expect(send("DELETE", "/api/v1/roles/SOCIETY_ADMIN/members/" + firstAdmin + inA, null, superToken),
                409, "LAST_SOCIETY_ADMIN");
        expect(send("DELETE", "/api/v1/societies/" + a.societyId() + "/admins/" + firstAdmin, null, superToken),
                409, "LAST_SOCIETY_ADMIN");

        // The platform appoints a second admin; then the first one can go.
        String mobile = randomMobile();
        UUID secondAdmin = UUID.fromString(sendOk("POST", "/api/v1/roles/SOCIETY_ADMIN/members" + inA,
                Map.of("name", "Second Admin", "mobile", mobile), superToken).get("userId").asString());
        send("DELETE", "/api/v1/roles/SOCIETY_ADMIN/members/" + firstAdmin + inA, null, superToken)
                .andExpect(status().isNoContent());
        send("GET", "/api/v1/residents", null, a.adminToken()).andExpect(status().isForbidden());
        sendOk("GET", "/api/v1/residents", null, accessToken(mobile));
        expect(send("DELETE", "/api/v1/roles/SOCIETY_ADMIN/members/" + secondAdmin + inA, null, superToken),
                409, "LAST_SOCIETY_ADMIN");
    }

    @Test
    void personRolesAndEffectivePermissions() throws Exception {
        UUID resident = a.resident101UserId();
        JsonNode roles = sendOk("PUT", "/api/v1/users/" + resident + "/roles",
                Map.of("roles", List.of("TREASURER", "HELPDESK_MANAGER")), a.adminToken());
        Map<String, JsonNode> byRole = index(roles.get("roles"), "code");
        assertThat(byRole.keySet()).containsExactlyInAnyOrder("RESIDENT", "TREASURER", "HELPDESK_MANAGER");
        assertThat(byRole.get("RESIDENT").get("removable").asBoolean()).isFalse();
        assertThat(byRole.get("TREASURER").get("removable").asBoolean()).isTrue();
        assertThat(roles.get("superAdmin").asBoolean()).isFalse();
        // What else the caller could give: staff roles not held yet; Society Admin only by the platform team.
        assertThat(texts(roles.get("assignable"), "code")).contains("SECRETARY", "SECURITY_ADMIN")
                .doesNotContain("TREASURER", "HELPDESK_MANAGER", "SOCIETY_ADMIN", "RESIDENT", "GUARD");
        assertThat(sendOk("GET", "/api/v1/users/" + userId(a.adminToken()) + "/roles", null, a.adminToken())
                .get("assignable")).isEmpty();

        Map<String, JsonNode> byPermission = index(
                sendOk("GET", "/api/v1/users/" + resident + "/permissions", null, a.adminToken()).get("permissions"), "code");
        assertThat(texts(byPermission.get("BILL_WAIVE").get("grantedBy"))).containsExactly("Treasurer");
        assertThat(texts(byPermission.get("COMPLAINT_ASSIGN").get("grantedBy"))).containsExactly("Helpdesk Manager");
        assertThat(texts(byPermission.get("NOTICE_READ").get("grantedBy")))
                .contains("Treasurer", "Helpdesk Manager", "Resident (Owner / Tenant)");
        assertThat(byPermission.get("BILL_WAIVE").get("module").asString()).isEqualTo("MAINTENANCE_BILLS");
        assertThat(byPermission).doesNotContainKey("ROLE_MANAGE");

        // The staff list shows people with their staff roles.
        JsonNode staff = sendOk("GET", "/api/v1/staff-members?q=aarav", null, a.adminToken());
        assertThat(staff.get("totalElements").asLong()).isEqualTo(1);
        assertThat(texts(staff.get("content").get(0).get("roles"), "code"))
                .containsExactlyInAnyOrder("TREASURER", "HELPDESK_MANAGER");
        assertThat(texts(sendOk("GET", "/api/v1/staff-members?role=SOCIETY_ADMIN", null, a.adminToken()).get("content"),
                "userId")).containsExactly(userId(a.adminToken()).toString());

        // All or nothing: a set containing a role that cannot be given changes nothing.
        expect(send("PUT", "/api/v1/users/" + resident + "/roles", Map.of("roles", List.of("HELPDESK_MANAGER", "GUARD")),
                a.adminToken()), 400, "ROLE_NOT_ASSIGNABLE");
        assertThat(index(sendOk("GET", "/api/v1/users/" + resident + "/roles", null, a.adminToken()).get("roles"), "code"))
                .containsKey("TREASURER");

        JsonNode after = sendOk("PUT", "/api/v1/users/" + resident + "/roles", Map.of("roles", List.of("HELPDESK_MANAGER")),
                a.adminToken());
        assertThat(index(after.get("roles"), "code").keySet()).containsExactlyInAnyOrder("RESIDENT", "HELPDESK_MANAGER");
        // The mobile app still sees a resident.
        assertThat(sendOk("GET", "/api/v1/users/me", null, a.resident101Token()).get("role").asString()).isEqualTo("RESIDENT");

        // Other societies cannot look the person up.
        expect(send("GET", "/api/v1/users/" + resident + "/roles", null, b.adminToken()), 404, "USER_NOT_FOUND");
        expect(send("GET", "/api/v1/users/" + resident + "/permissions", null, b.adminToken()), 404, "USER_NOT_FOUND");
        expect(send("PUT", "/api/v1/users/" + resident + "/roles", Map.of("roles", List.of("TREASURER")), b.adminToken()),
                404, "USER_NOT_FOUND");
    }

    @Test
    void catalogueListsTheMatrix() throws Exception {
        JsonNode catalogue = sendOk("GET", "/api/v1/permissions", null, a.adminToken());
        assertThat(texts(catalogue.get("actions"))).startsWith("VIEW", "CREATE", "EDIT", "DELETE");
        Map<String, JsonNode> cells = cells(catalogue);
        assertThat(cells.get("RESIDENT_VIEW").get("action").asString()).isEqualTo("VIEW");
        assertThat(cells.get("RESIDENT_VIEW").get("module").asString()).isEqualTo("RESIDENTS");
        assertThat(cells.get("EMERGENCY_RESPOND").get("scope").asString()).isEqualTo("GUARD_APP");
        assertThat(cells.values()).noneMatch(c -> "PLATFORM".equals(c.get("scope").asString()));
        assertThat(cells(sendOk("GET", "/api/v1/permissions", null, worlds().superAdminToken())))
                .containsKey("PLATFORM_ROLE_MANAGE");
    }

    // ------------------------------------------------------------------ helpers

    private record Person(UUID userId, String token) {
    }

    /** A person holding {@code roleCode} in the society, written straight to the database. */
    private Person person(UUID societyId, String roleCode, String name) throws Exception {
        String mobile = randomMobile();
        UUID userId = data.user(mobile, name, UserStatus.ACTIVE).getId();
        data.membership(userId, societyId, roleCode, SocietyMembership.Status.ACTIVE);
        return new Person(userId, accessToken(mobile));
    }

    /** A new person given {@code roleCode} by the society admin through the API. */
    private Person giveNew(World world, String roleCode, String name) throws Exception {
        String mobile = randomMobile();
        UUID userId = UUID.fromString(sendOk("POST", "/api/v1/roles/" + roleCode + "/members",
                Map.of("name", name, "mobile", mobile), world.adminToken()).get("userId").asString());
        return new Person(userId, accessToken(mobile));
    }

    private JsonNode createRole(String token, String name, String... permissions) throws Exception {
        return sendOk("POST", "/api/v1/roles", Map.of("name", name, "permissions", List.of(permissions)), token);
    }

    private UUID userId(String token) throws Exception {
        return UUID.fromString(sendOk("GET", "/api/v1/users/me", null, token).get("id").asString());
    }

    private static void expect(ResultActions result, int status, String code) throws Exception {
        result.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }

    /** Every permission of the catalogue by code, with its module added as {@code module}. */
    private Map<String, JsonNode> cells(JsonNode catalogue) {
        Map<String, JsonNode> cells = new HashMap<>();
        catalogue.get("groups").forEach(g -> g.get("modules").forEach(m -> m.get("permissions").forEach(p -> {
            tools.jackson.databind.node.ObjectNode cell = (tools.jackson.databind.node.ObjectNode) p.deepCopy();
            cell.put("module", m.get("code").asString());
            cells.put(p.get("code").asString(), cell);
        })));
        return cells;
    }

    private static Map<String, JsonNode> index(JsonNode array, String field) {
        Map<String, JsonNode> byKey = new LinkedHashMap<>();
        array.forEach(n -> byKey.put(n.get(field).asString(), n));
        return byKey;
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
