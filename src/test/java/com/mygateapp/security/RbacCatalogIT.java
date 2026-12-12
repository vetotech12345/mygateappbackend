package com.mygateapp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.users.enums.UserStatus;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Role templates and the permission catalog (V13, V14, V15). The first test freezes the grants of the four original
 * roles: configurable roles must not change what existing admins, residents and guards can do, even after V15 split
 * the coarse codes into one code per operation.
 */
class RbacCatalogIT extends IntegrationTest {

    /** V15: a coarse code was replaced by these codes (codes that stayed list themselves). */
    private static final Map<String, Set<String>> SPLIT_IN_V15 = Map.of(
            "RESIDENT_MANAGE", Set.of("RESIDENT_CREATE", "RESIDENT_EDIT", "RESIDENT_DELETE", "RESIDENT_APPROVE"),
            "STAFF_MANAGE", Set.of("STAFF_CREATE", "STAFF_EDIT"),
            "VEHICLE_MANAGE", Set.of("VEHICLE_VIEW", "VEHICLE_CREATE", "VEHICLE_EDIT", "VEHICLE_APPROVE"),
            "GUARD_MANAGE", Set.of("GUARD_VIEW", "GUARD_CREATE", "GUARD_EDIT", "GUARD_ASSIGN"),
            "BILLING_MANAGE", Set.of("BILL_VIEW", "BILL_CREATE", "BILL_PAYMENT_RECORD", "BILL_WAIVE"),
            "COMPLAINT_MANAGE", Set.of("COMPLAINT_VIEW", "COMPLAINT_EDIT", "COMPLAINT_ASSIGN"),
            "NOTICE_MANAGE", Set.of("NOTICE_CREATE", "NOTICE_EDIT", "NOTICE_DELETE", "NOTICE_PUBLISH"),
            "AMENITY_MANAGE", Set.of("AMENITY_MANAGE", "AMENITY_VIEW", "AMENITY_APPROVE"),
            "PARKING_PAYMENT_MANAGE", Set.of("PARKING_PAYMENT_MANAGE", "PARKING_PAYMENT_RECORD"),
            "REPORT_VIEW", Set.of("REPORT_VIEW", "REPORT_EXPORT"));

    /** Where every V15 code sits on the matrix. */
    private static final Map<String, String> V15_CELLS = Map.ofEntries(
            Map.entry("RESIDENT_CREATE", "RESIDENTS/CREATE"), Map.entry("RESIDENT_EDIT", "RESIDENTS/EDIT"),
            Map.entry("RESIDENT_DELETE", "RESIDENTS/DELETE"), Map.entry("RESIDENT_APPROVE", "RESIDENTS/APPROVE"),
            Map.entry("STAFF_CREATE", "DOMESTIC_HELP/CREATE"), Map.entry("STAFF_EDIT", "DOMESTIC_HELP/EDIT"),
            Map.entry("VEHICLE_VIEW", "VEHICLES/VIEW"), Map.entry("VEHICLE_CREATE", "VEHICLES/CREATE"),
            Map.entry("VEHICLE_EDIT", "VEHICLES/EDIT"), Map.entry("VEHICLE_APPROVE", "VEHICLES/APPROVE"),
            Map.entry("GUARD_VIEW", "SECURITY_GUARDS/VIEW"), Map.entry("GUARD_CREATE", "SECURITY_GUARDS/CREATE"),
            Map.entry("GUARD_EDIT", "SECURITY_GUARDS/EDIT"), Map.entry("GUARD_ASSIGN", "SECURITY_GUARDS/ASSIGN"),
            Map.entry("BILL_VIEW", "MAINTENANCE_BILLS/VIEW"), Map.entry("BILL_CREATE", "MAINTENANCE_BILLS/CREATE"),
            Map.entry("BILL_PAYMENT_RECORD", "MAINTENANCE_BILLS/EDIT"), Map.entry("BILL_WAIVE", "MAINTENANCE_BILLS/APPROVE"),
            Map.entry("PARKING_PAYMENT_RECORD", "PARKING_PAYMENTS/CREATE"),
            Map.entry("PARKING_PAYMENT_MANAGE", "PARKING_PAYMENTS/APPROVE"),
            Map.entry("COMPLAINT_VIEW", "COMPLAINTS/VIEW"), Map.entry("COMPLAINT_EDIT", "COMPLAINTS/EDIT"),
            Map.entry("COMPLAINT_ASSIGN", "COMPLAINTS/ASSIGN"), Map.entry("AMENITY_VIEW", "AMENITIES/VIEW"),
            Map.entry("AMENITY_APPROVE", "AMENITIES/APPROVE"), Map.entry("AMENITY_MANAGE", "AMENITIES/MANAGE"),
            Map.entry("NOTICE_CREATE", "NOTICES/CREATE"), Map.entry("NOTICE_EDIT", "NOTICES/EDIT"),
            Map.entry("NOTICE_DELETE", "NOTICES/DELETE"), Map.entry("NOTICE_PUBLISH", "NOTICES/APPROVE"),
            Map.entry("REPORT_EXPORT", "SOCIETY_REPORTS/EXPORT"));

    /** SOCIETY_ADMIN grants from V8, V9 and V11. */
    private static final Set<String> SOCIETY_ADMIN_BEFORE_V13 = Set.of(
            "SOCIETY_VIEW", "SOCIETY_UPDATE", "STRUCTURE_MANAGE", "RESIDENT_VIEW", "RESIDENT_MANAGE", "GUARD_MANAGE",
            "GATE_MANAGE", "VISITOR_LOG_VIEW", "DELIVERY_LOG_VIEW", "STAFF_VIEW", "STAFF_MANAGE", "COMPLAINT_MANAGE",
            "NOTICE_MANAGE", "NOTICE_READ", "REPORT_VIEW", "AUDIT_VIEW",
            "PARKING_VIEW", "PARKING_SETTINGS_MANAGE", "PARKING_INVENTORY_MANAGE", "PARKING_ALLOCATION_MANAGE",
            "VEHICLE_MANAGE", "PARKING_RATE_MANAGE", "PARKING_PAYMENT_MANAGE", "PARKING_LOG_VIEW", "PARKING_REPORT_VIEW",
            "AMENITY_MANAGE", "BILLING_MANAGE");

    private static final Set<String> PLATFORM_BEFORE_V13 = Set.of(
            "PLATFORM_SOCIETY_CREATE", "PLATFORM_SOCIETY_STATUS", "PLATFORM_ADMIN_MANAGE", "PLATFORM_STATS_VIEW",
            "PLATFORM_SETTINGS_MANAGE", "PLATFORM_USER_STATUS");

    private static final Set<String> RESIDENT_BEFORE_V13 = Set.of(
            "FLAT_VIEW_OWN", "RESIDENT_REQUEST", "FAMILY_MANAGE", "VISITOR_INVITE", "VISITOR_DECIDE", "VISITOR_VIEW_OWN",
            "DELIVERY_DECIDE", "DELIVERY_VIEW_OWN", "STAFF_VIEW_OWN", "COMPLAINT_CREATE", "COMPLAINT_VIEW_OWN",
            "NOTICE_READ", "PARKING_VIEW", "VEHICLE_REGISTER_OWN", "PARKING_REQUEST", "PARKING_VIEW_OWN",
            "COMMUNITY_PARTICIPATE", "GATE_PASS_CREATE", "KID_PASS_CREATE", "EMERGENCY_RAISE", "AMENITY_BOOK",
            "BILL_VIEW_OWN");

    private static final Set<String> GUARD_BEFORE_V13 = Set.of(
            "GATE_VISITOR_OPERATE", "GATE_DELIVERY_OPERATE", "GATE_STAFF_OPERATE", "GATE_LOG_VIEW", "NOTICE_READ",
            "PARKING_VIEW", "GATE_VEHICLE_OPERATE", "EMERGENCY_RESPOND");

    private static final Set<String> ROLE_ADMINISTRATION = Set.of("ROLE_VIEW", "ROLE_MANAGE", "ROLE_ASSIGN");

    /** V16: the office on emergency alerts, the gate pass log and polls & events. */
    private static final Set<String> OFFICE_SAFETY_AND_COMMUNITY = Set.of("EMERGENCY_ALERT_VIEW", "EMERGENCY_ALERT_MANAGE",
            "GATE_PASS_LOG_VIEW", "COMMUNITY_VIEW", "COMMUNITY_MODERATE");

    /** V18: the office approves domestic help residents register; residents register their own. */
    private static final Set<String> STAFF_REGISTRATION_OFFICE = Set.of("STAFF_APPROVE");
    private static final Set<String> STAFF_REGISTRATION_RESIDENT = Set.of("STAFF_REGISTER_OWN");

    /** V23: the late fee policy and bill reminders, set by whoever approves waivers. */
    private static final Set<String> BILLING_SETTINGS = Set.of("BILL_SETTINGS_MANAGE");

    private static final List<String> NEW_TEMPLATES = List.of(
            "COMMUNITY_ADMIN", "SOCIETY_MANAGER", "PRESIDENT", "SECRETARY", "TREASURER", "ACCOUNTANT", "AUDITOR",
            "SECURITY_ADMIN", "SECURITY_MANAGER", "HELPDESK_MANAGER", "FACILITY_MANAGER", "UTILITY_MANAGER",
            "READ_ONLY_ADMIN");

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RolePermissionRegistry registry;

    @Test
    void originalRolesKeepTheirPermissionsAndAdminsGainRoleManagement() {
        // Everything admins could do before, in V15's codes, plus role management.
        assertThat(granted("SUPER_ADMIN")).isEqualTo(union(PLATFORM_BEFORE_V13, afterV15(SOCIETY_ADMIN_BEFORE_V13),
                ROLE_ADMINISTRATION, Set.of("PLATFORM_ROLE_MANAGE"), OFFICE_SAFETY_AND_COMMUNITY, STAFF_REGISTRATION_OFFICE,
                BILLING_SETTINGS));
        assertThat(granted("SOCIETY_ADMIN")).isEqualTo(union(afterV15(SOCIETY_ADMIN_BEFORE_V13), ROLE_ADMINISTRATION,
                OFFICE_SAFETY_AND_COMMUNITY, STAFF_REGISTRATION_OFFICE, BILLING_SETTINGS));
        assertThat(granted("RESIDENT")).isEqualTo(union(RESIDENT_BEFORE_V13, STAFF_REGISTRATION_RESIDENT));
        assertThat(granted("GUARD")).isEqualTo(GUARD_BEFORE_V13);

        registry.reload();
        assertThat(names(registry.permissionsOf(Role.RESIDENT))).isEqualTo(union(RESIDENT_BEFORE_V13, STAFF_REGISTRATION_RESIDENT));
        assertThat(names(registry.permissionsOf(Role.GUARD))).isEqualTo(GUARD_BEFORE_V13);
        assertThat(registry.has(Role.SOCIETY_ADMIN, Permission.ROLE_ASSIGN)).isTrue();
    }

    @Test
    void everyPermissionCodeIsCataloguedOnTheMatrix() {
        Set<String> enumCodes = Arrays.stream(Permission.values()).map(Enum::name).collect(Collectors.toSet());
        assertThat(new HashSet<>(jdbc.queryForList("SELECT code FROM permissions", String.class))).isEqualTo(enumCodes);
        // Constraints make module, action and scope mandatory; every module referenced exists.
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM permissions p LEFT JOIN permission_modules m ON m.code = p.module_code
                WHERE m.code IS NULL""", Integer.class)).isZero();
        // App permissions are not matrix cells; everything else is one cell.
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM permissions WHERE scope IN ('RESIDENT_APP', 'GUARD_APP') AND action <> 'USE'",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM (SELECT module_code, action FROM permissions WHERE scope IN ('PLATFORM', 'SOCIETY')
                                      GROUP BY module_code, action HAVING COUNT(*) > 1) d""", Integer.class)).isZero();
    }

    @Test
    void templatesAreSeededAsSystemRoles() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT code, scope, base_type, status, is_system FROM roles WHERE society_id IS NULL");
        Map<String, Map<String, Object>> byCode = rows.stream()
                .collect(Collectors.toMap(r -> (String) r.get("code"), r -> r));
        assertThat(byCode.keySet()).containsExactlyInAnyOrderElementsOf(
                Stream.concat(Stream.of("SUPER_ADMIN", "SOCIETY_ADMIN", "RESIDENT", "GUARD"), NEW_TEMPLATES.stream()).toList());
        assertThat(byCode.get("SUPER_ADMIN")).containsEntry("base_type", "PLATFORM").containsEntry("scope", "PLATFORM");
        assertThat(byCode.get("SOCIETY_ADMIN")).containsEntry("base_type", "ADMIN");
        assertThat(byCode.get("RESIDENT")).containsEntry("base_type", "RESIDENT");
        assertThat(byCode.get("GUARD")).containsEntry("base_type", "GUARD");
        rows.forEach(r -> assertThat(r).containsEntry("status", "ACTIVE").containsEntry("is_system", true));

        registry.reload();
        for (String template : NEW_TEMPLATES) {
            assertThat(byCode.get(template)).containsEntry("base_type", "ADMIN").containsEntry("scope", "SOCIETY");
            // Every dashboard role can open the society context and read notices.
            assertThat(registry.has(template, Permission.SOCIETY_VIEW)).as(template).isTrue();
            assertThat(registry.has(template, Permission.NOTICE_READ)).as(template).isTrue();
            assertThat(registry.permissionsOf(template)).as(template)
                    .doesNotContain(Permission.ROLE_MANAGE, Permission.ROLE_ASSIGN);
        }
        assertThat(registry.has("TREASURER", Permission.PARKING_PAYMENT_MANAGE)).isTrue();
        assertThat(registry.has("HELPDESK_MANAGER", Permission.COMPLAINT_EDIT)).isTrue();
        assertThat(registry.has("HELPDESK_MANAGER", Permission.COMPLAINT_ASSIGN)).isTrue();
        assertThat(registry.has("HELPDESK_MANAGER", Permission.BILL_VIEW)).isFalse();
    }

    /** Read-only users cannot modify records: the read-only templates hold nothing but View (and, for audits, Export). */
    @Test
    void whoeverRegistersDomesticHelpApprovesWhatResidentsRegister() {
        // V18: approving a resident's registration is the same power as registering the person directly.
        assertThat(holders("STAFF_APPROVE")).containsExactlyInAnyOrderElementsOf(holders("STAFF_CREATE"));
        assertThat(holders("STAFF_APPROVE")).contains("SUPER_ADMIN", "SOCIETY_ADMIN");
        assertThat(jdbc.queryForMap("SELECT module_code, action, scope FROM permissions WHERE code = 'STAFF_APPROVE'"))
                .containsEntry("module_code", "DOMESTIC_HELP").containsEntry("action", "APPROVE").containsEntry("scope", "SOCIETY");
        assertThat(jdbc.queryForMap("SELECT module_code, action, scope FROM permissions WHERE code = 'STAFF_REGISTER_OWN'"))
                .containsEntry("module_code", "RESIDENT_APP").containsEntry("action", "USE").containsEntry("scope", "RESIDENT_APP");
        assertThat(holders("STAFF_REGISTER_OWN")).containsExactly("RESIDENT");
    }

    @Test
    void readOnlyTemplatesChangeNothing() {
        assertThat(actionsOf("READ_ONLY_ADMIN")).containsExactly("VIEW");
        assertThat(actionsOf("AUDITOR")).containsExactlyInAnyOrder("VIEW", "EXPORT");
        // V15: they also see the modules that used to have a "manage" code only.
        assertThat(granted("READ_ONLY_ADMIN")).contains("COMPLAINT_VIEW", "BILL_VIEW", "AMENITY_VIEW", "GUARD_VIEW",
                "VEHICLE_VIEW");
        assertThat(granted("AUDITOR")).contains("BILL_VIEW", "AUDIT_VIEW", "REPORT_EXPORT");
    }

    /** Only authorized roles approve financial transactions; bookkeeping can be given to more people. */
    @Test
    void onlyFinanceRolesHandleMoneyAndOnlyApproversWaive() {
        List<String> approvers = List.of("SUPER_ADMIN", "SOCIETY_ADMIN", "TREASURER");
        List<String> bookkeepers = List.of("SUPER_ADMIN", "SOCIETY_ADMIN", "TREASURER", "ACCOUNTANT");
        assertThat(holders("BILL_WAIVE")).containsExactlyInAnyOrderElementsOf(approvers);
        assertThat(holders("BILL_SETTINGS_MANAGE")).containsExactlyInAnyOrderElementsOf(approvers);
        assertThat(jdbc.queryForMap("SELECT module_code, action, scope FROM permissions WHERE code = 'BILL_SETTINGS_MANAGE'"))
                .containsEntry("module_code", "MAINTENANCE_BILLS").containsEntry("action", "MANAGE")
                .containsEntry("scope", "SOCIETY");
        assertThat(holders("PARKING_PAYMENT_MANAGE")).containsExactlyInAnyOrderElementsOf(approvers);
        assertThat(holders("PARKING_RATE_MANAGE")).containsExactlyInAnyOrderElementsOf(approvers);
        assertThat(holders("BILL_CREATE")).containsExactlyInAnyOrderElementsOf(bookkeepers);
        assertThat(holders("BILL_PAYMENT_RECORD")).containsExactlyInAnyOrderElementsOf(bookkeepers);
        assertThat(holders("PARKING_PAYMENT_RECORD")).containsExactlyInAnyOrderElementsOf(bookkeepers);
        assertThat(holders("BILL_VIEW")).containsExactlyInAnyOrder("SUPER_ADMIN", "SOCIETY_ADMIN", "TREASURER", "ACCOUNTANT",
                "AUDITOR", "READ_ONLY_ADMIN");
    }

    @Test
    void v15SplitTheCoarseCodesIntoOneCodePerOperation() {
        assertThat(jdbc.queryForList("SELECT code FROM permissions WHERE code IN ('RESIDENT_MANAGE', 'STAFF_MANAGE', "
                + "'VEHICLE_MANAGE', 'GUARD_MANAGE', 'BILLING_MANAGE', 'COMPLAINT_MANAGE', 'NOTICE_MANAGE')", String.class))
                .isEmpty();
        Map<String, String> cells = jdbc.queryForList("SELECT code, module_code || '/' || action AS cell FROM permissions")
                .stream().collect(Collectors.toMap(r -> (String) r.get("code"), r -> (String) r.get("cell")));
        V15_CELLS.forEach((code, cell) -> assertThat(cells.get(code)).as(code).isEqualTo(cell));
        // The matrix lists society permissions module by module, without gaps or ties.
        List<Integer> order = jdbc.queryForList("SELECT sort_order FROM permissions ORDER BY sort_order", Integer.class);
        assertThat(order).doesNotHaveDuplicates();
        // Templates were rewritten too: nobody kept a code that no longer exists, and the Accountant cannot waive.
        assertThat(granted("ACCOUNTANT")).contains("BILL_CREATE", "BILL_PAYMENT_RECORD", "PARKING_PAYMENT_RECORD")
                .doesNotContain("BILL_WAIVE", "PARKING_PAYMENT_MANAGE");
        assertThat(granted("SECRETARY")).containsAll(afterV15(Set.of("RESIDENT_MANAGE", "COMPLAINT_MANAGE", "NOTICE_MANAGE",
                "AMENITY_MANAGE", "REPORT_VIEW")));
        assertThat(granted("SECURITY_MANAGER")).containsAll(SPLIT_IN_V15.get("GUARD_MANAGE"));
    }

    @Test
    void databaseRefusesPlatformAndAppPermissionsOnSocietyRoles() {
        assertGrantRefused("TREASURER", "PLATFORM_ADMIN_MANAGE");
        assertGrantRefused("SOCIETY_ADMIN", "PLATFORM_SOCIETY_CREATE");
        assertGrantRefused("TREASURER", "VISITOR_INVITE");
        assertGrantRefused("SOCIETY_ADMIN", "GATE_VISITOR_OPERATE");
        assertGrantRefused("GUARD", "VISITOR_INVITE");
        assertGrantRefused("RESIDENT", "GATE_VISITOR_OPERATE");
        // V14: responding to emergencies is a guard app permission.
        assertGrantRefused("SECURITY_ADMIN", "EMERGENCY_RESPOND");
    }

    /**
     * A role can only be handed out by someone holding all of its permissions, so Society Admins (and the platform)
     * must hold every society permission for every staff template to be assignable (V14).
     */
    @Test
    void adminsHoldEverySocietyPermission() {
        Set<String> society = new HashSet<>(jdbc.queryForList("SELECT code FROM permissions WHERE scope = 'SOCIETY'",
                String.class));
        assertThat(granted("SOCIETY_ADMIN")).containsAll(society);
        assertThat(granted("SUPER_ADMIN")).containsAll(society);
        assertThat(holders("EMERGENCY_RESPOND")).containsExactly("GUARD");
        for (String template : NEW_TEMPLATES) {
            assertThat(society).as(template).containsAll(granted(template));
        }
    }

    @Test
    void databaseKeepsRolesInsideTheirSociety() {
        UUID societyA = data.society("Rbac A").getId();
        UUID societyB = data.society("Rbac B").getId();
        UUID user = data.user(randomMobile(), "Committee Member", UserStatus.ACTIVE).getId();

        // Platform role in a society membership.
        assertThatThrownBy(() -> insertMembership(societyA, user, "SUPER_ADMIN"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // A custom role of society A is usable in A only.
        String custom = "C_" + Integer.toString(ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE), 36).toUpperCase();
        jdbc.update("""
                INSERT INTO roles (code, description, scope, name, category, base_type, society_id)
                VALUES (?, 'Custom', 'SOCIETY', ?, 'CUSTOM', 'ADMIN', ?)""", custom, "Garden committee " + custom, societyA);
        assertThatThrownBy(() -> insertMembership(societyB, user, custom)).isInstanceOf(DataIntegrityViolationException.class);
        insertMembership(societyA, user, custom);
        assertThatThrownBy(() -> jdbc.update("UPDATE society_memberships SET society_id = ? WHERE user_id = ? AND role_code = ?",
                societyB, user, custom)).isInstanceOf(DataIntegrityViolationException.class);

        // Custom roles are administrative, never system roles, and names are unique within the society.
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO roles (code, description, scope, name, category, base_type, society_id)
                VALUES (?, 'x', 'SOCIETY', 'Fake guard', 'CUSTOM', 'GUARD', ?)""", custom + "G", societyA))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO roles (code, description, scope, name, category, base_type, society_id)
                VALUES (?, 'x', 'SOCIETY', ?, 'CUSTOM', 'ADMIN', ?)""", custom + "D", "GARDEN COMMITTEE " + custom, societyA))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** {@code codes} as V15 wrote them: coarse codes replaced by their split codes. */
    private static Set<String> afterV15(Set<String> codes) {
        Set<String> result = new HashSet<>();
        codes.forEach(code -> result.addAll(SPLIT_IN_V15.getOrDefault(code, Set.of(code))));
        return result;
    }

    private List<String> actionsOf(String role) {
        return jdbc.queryForList("""
                SELECT DISTINCT p.action FROM role_permissions rp JOIN permissions p ON p.code = rp.permission_code
                WHERE rp.role_code = ?""", String.class, role);
    }

    private Set<String> granted(String role) {
        return new HashSet<>(jdbc.queryForList("SELECT permission_code FROM role_permissions WHERE role_code = ?",
                String.class, role));
    }

    /** Templates holding the permission (custom roles created by other tests are ignored). */
    private List<String> holders(String permission) {
        return jdbc.queryForList("""
                SELECT rp.role_code FROM role_permissions rp JOIN roles r ON r.code = rp.role_code
                WHERE rp.permission_code = ? AND r.society_id IS NULL""", String.class, permission);
    }

    private void assertGrantRefused(String role, String permission) {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO role_permissions (role_code, permission_code) VALUES (?, ?)",
                role, permission)).as(role + " -> " + permission).isInstanceOf(DataIntegrityViolationException.class);
    }

    private void insertMembership(UUID societyId, UUID userId, String roleCode) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO society_memberships (id, society_id, user_id, role_code, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)""", UUID.randomUUID(), societyId, userId, roleCode, now, now);
    }

    private static Set<String> names(Set<Permission> permissions) {
        return permissions.stream().map(Enum::name).collect(Collectors.toSet());
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        Set<String> all = new HashSet<>();
        for (Set<String> s : sets) {
            all.addAll(s);
        }
        return all;
    }
}
