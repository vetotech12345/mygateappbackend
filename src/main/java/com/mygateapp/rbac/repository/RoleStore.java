package com.mygateapp.rbac.repository;

import com.mygateapp.security.RoleType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * SQL access to roles, grants, the permission catalogue and role memberships for the role management API. The security
 * layer reads the same tables through {@link com.mygateapp.security.RolePermissionRegistry}.
 */
@Repository
public class RoleStore {

    public record RoleRow(UUID id, String code, String name, String description, String category, RoleType type,
                          String scope, UUID societyId, boolean system, String status, Instant createdAt,
                          Instant updatedAt, long version) {

        /** A society's own role (not a template). */
        public boolean custom() {
            return societyId != null;
        }

        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    public record PermissionRow(String code, String description, String action, String scope, String moduleCode,
                                String moduleName, String groupCode, String groupName) {
    }

    public record MemberRow(UUID userId, String name, String mobile, String email, String status, Instant since,
                            UUID assignedBy) {
    }

    /** One role a user holds (or awaits) in a society. */
    public record MembershipRow(String roleCode, String roleName, RoleType type, boolean custom, boolean roleActive,
                                String status, Instant since, UUID assignedBy) {
    }

    public record StaffRow(UUID userId, String name, String mobile, String email) {
    }

    public record StaffRoleRow(UUID userId, String code, String name, RoleType type, boolean custom, boolean active) {
    }

    private static final String ROLE_COLUMNS = "id, code, name, description, category, base_type, scope, society_id, "
            + "is_system, status, created_at, updated_at, version";

    private static final RowMapper<RoleRow> ROLE = (rs, i) -> new RoleRow(rs.getObject("id", UUID.class),
            rs.getString("code"), rs.getString("name"), rs.getString("description"), rs.getString("category"),
            RoleType.valueOf(rs.getString("base_type")), rs.getString("scope"), rs.getObject("society_id", UUID.class),
            rs.getBoolean("is_system"), rs.getString("status"), instant(rs, "created_at"), instant(rs, "updated_at"),
            rs.getLong("version"));

    private static final RowMapper<MemberRow> MEMBER = (rs, i) -> new MemberRow(rs.getObject("id", UUID.class),
            rs.getString("name"), rs.getString("mobile"), rs.getString("email"), rs.getString("status"),
            instant(rs, "created_at"), rs.getObject("assigned_by", UUID.class));

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public RoleStore(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    // ---------------------------------------------------------------------- roles

    public Optional<RoleRow> find(String code) {
        return jdbc.query("SELECT " + ROLE_COLUMNS + " FROM roles WHERE code = ?", ROLE, code).stream().findFirst();
    }

    /** Loads the role and locks it against concurrent changes until the transaction ends. */
    public Optional<RoleRow> lock(String code) {
        return jdbc.query("SELECT " + ROLE_COLUMNS + " FROM roles WHERE code = ? FOR UPDATE", ROLE, code)
                .stream().findFirst();
    }

    /** Loads the role and keeps it from being changed or deleted (other readers are not blocked). */
    public Optional<RoleRow> lockShared(String code) {
        return jdbc.query("SELECT " + ROLE_COLUMNS + " FROM roles WHERE code = ? FOR SHARE", ROLE, code)
                .stream().findFirst();
    }

    /**
     * Roles usable in {@code societyId}: the society-level templates, then the society's custom roles. With a null
     * society: every template, the platform role included.
     */
    public List<RoleRow> available(UUID societyId) {
        if (societyId == null) {
            return jdbc.query("SELECT " + ROLE_COLUMNS + " FROM roles WHERE society_id IS NULL"
                    + " ORDER BY sort_order, lower(name)", ROLE);
        }
        return jdbc.query("SELECT " + ROLE_COLUMNS + " FROM roles"
                + " WHERE (society_id IS NULL AND scope = 'SOCIETY') OR society_id = ?"
                + " ORDER BY society_id IS NOT NULL, sort_order, lower(name)", ROLE, societyId);
    }

    public long countCustom(UUID societyId) {
        return count("SELECT count(*) FROM roles WHERE society_id = ?", societyId);
    }

    /**
     * Whether another role shown next to it has this name (case-insensitive): a template, or a custom role of
     * {@code societyId}. With a null society only templates are compared.
     */
    public boolean nameTaken(String name, UUID societyId, String exceptCode) {
        if (societyId == null) {
            return exists("SELECT 1 FROM roles WHERE lower(name) = lower(?) AND code <> ? AND society_id IS NULL",
                    name, exceptCode == null ? "" : exceptCode);
        }
        return exists("SELECT 1 FROM roles WHERE lower(name) = lower(?) AND code <> ?"
                + " AND (society_id IS NULL OR society_id = ?)", name, exceptCode == null ? "" : exceptCode, societyId);
    }

    /** A society's custom (staff) role. */
    public void insertCustom(String code, String name, String description, UUID societyId, UUID actor, Instant now) {
        Timestamp at = Timestamp.from(now);
        jdbc.update("""
                INSERT INTO roles (code, description, scope, name, category, base_type, society_id, is_system, status,
                                   sort_order, created_at, created_by, updated_at, updated_by)
                VALUES (?, ?, 'SOCIETY', ?, 'CUSTOM', 'ADMIN', ?, false, 'ACTIVE', 1000, ?, ?, ?, ?)
                """, code, description, name, societyId, at, actor, at, actor);
    }

    public void update(String code, String name, String description, UUID actor, Instant now) {
        jdbc.update("""
                UPDATE roles SET name = ?, description = ?, updated_at = ?, updated_by = ?, version = version + 1
                WHERE code = ?""", name, description, Timestamp.from(now), actor, code);
    }

    public void updateStatus(String code, String status, UUID actor, Instant now) {
        jdbc.update("""
                UPDATE roles SET status = ?, updated_at = ?, updated_by = ?, version = version + 1
                WHERE code = ?""", status, Timestamp.from(now), actor, code);
    }

    /** Deletes the role with its grants and ended memberships (the audit log keeps the history). */
    public void delete(String code) {
        jdbc.update("DELETE FROM society_memberships WHERE role_code = ? AND status = 'INACTIVE'", code);
        jdbc.update("DELETE FROM roles WHERE code = ?", code);
    }

    // --------------------------------------------------------------------- grants

    public Set<String> grants(String code) {
        return new TreeSet<>(jdbc.queryForList(
                "SELECT permission_code FROM role_permissions WHERE role_code = ?", String.class, code));
    }

    /** Permission codes of several roles at once, by role code (a role without grants is absent). */
    public Map<String, Set<String>> grants(Collection<String> codes) {
        Map<String, Set<String>> result = new HashMap<>();
        if (codes.isEmpty()) {
            return result;
        }
        named.query("SELECT role_code, permission_code FROM role_permissions WHERE role_code IN (:codes)",
                new MapSqlParameterSource("codes", codes), rs -> {
                    result.computeIfAbsent(rs.getString(1), k -> new TreeSet<>()).add(rs.getString(2));
                });
        return result;
    }

    public Map<String, Integer> grantCounts() {
        Map<String, Integer> counts = new HashMap<>();
        jdbc.query("SELECT role_code, count(*) FROM role_permissions GROUP BY role_code",
                rs -> {
                    counts.put(rs.getString(1), rs.getInt(2));
                });
        return counts;
    }

    public void grant(String code, Collection<String> permissions, UUID actor, Instant now) {
        if (permissions.isEmpty()) {
            return;
        }
        Timestamp at = Timestamp.from(now);
        jdbc.batchUpdate("INSERT INTO role_permissions (role_code, permission_code, granted_at, granted_by) VALUES (?, ?, ?, ?)",
                permissions.stream().map(p -> new Object[] {code, p, at, actor}).toList());
    }

    public void revoke(String code, Collection<String> permissions) {
        if (permissions.isEmpty()) {
            return;
        }
        named.update("DELETE FROM role_permissions WHERE role_code = :code AND permission_code IN (:permissions)",
                new MapSqlParameterSource("code", code).addValue("permissions", permissions));
    }

    // ------------------------------------------------------------------ catalogue

    /** Every permission with its module and group, in matrix order. */
    public List<PermissionRow> catalogue() {
        return jdbc.query("""
                SELECT p.code, p.description, p.action, p.scope, m.code, m.name, m.group_code, m.group_name
                FROM permissions p
                JOIN permission_modules m ON m.code = p.module_code
                ORDER BY m.sort_order, p.sort_order, p.code
                """, (rs, i) -> new PermissionRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8)));
    }

    // ---------------------------------------------------------------- memberships

    /**
     * Active members per role in {@code societyId}; with a null society, across all societies plus the platform roles.
     */
    public Map<String, Long> memberCounts(UUID societyId) {
        Map<String, Long> counts = new HashMap<>();
        if (societyId == null) {
            jdbc.query("SELECT role_code, count(*) FROM society_memberships WHERE status = 'ACTIVE' GROUP BY role_code",
                    rs -> {
                        counts.put(rs.getString(1), rs.getLong(2));
                    });
            jdbc.query("SELECT role_code, count(*) FROM user_roles GROUP BY role_code",
                    rs -> {
                        counts.merge(rs.getString(1), rs.getLong(2), Long::sum);
                    });
        } else {
            jdbc.query("""
                    SELECT role_code, count(*) FROM society_memberships
                    WHERE society_id = ? AND status = 'ACTIVE' GROUP BY role_code""",
                    rs -> {
                        counts.put(rs.getString(1), rs.getLong(2));
                    }, societyId);
        }
        return counts;
    }

    public long memberCount(String code, UUID societyId) {
        if (societyId == null) {
            return count("SELECT count(*) FROM society_memberships WHERE role_code = ? AND status = 'ACTIVE'", code)
                    + count("SELECT count(*) FROM user_roles WHERE role_code = ?", code);
        }
        return count("SELECT count(*) FROM society_memberships WHERE role_code = ? AND society_id = ? AND status = 'ACTIVE'",
                code, societyId);
    }

    /** Memberships that grant the role or wait for approval, in any society. */
    public long holders(String code) {
        return count("SELECT count(*) FROM society_memberships WHERE role_code = ? AND status IN ('ACTIVE', 'PENDING')",
                code);
    }

    public boolean holds(UUID userId, String code) {
        return exists("SELECT 1 FROM society_memberships WHERE user_id = ? AND role_code = ? AND status IN ('ACTIVE', 'PENDING')",
                userId, code);
    }

    /** The user has (or had) any membership in the society. */
    public boolean belongsTo(UUID userId, UUID societyId) {
        return exists("SELECT 1 FROM society_memberships WHERE user_id = ? AND society_id = ?", userId, societyId);
    }

    public boolean isSuperAdmin(UUID userId) {
        return exists("SELECT 1 FROM user_roles WHERE user_id = ? AND role_code = 'SUPER_ADMIN'", userId);
    }

    /** The user's current roles (active or awaiting approval) in the society. */
    public List<MembershipRow> memberships(UUID userId, UUID societyId) {
        return jdbc.query("""
                SELECT r.code, r.name, r.base_type, r.society_id IS NOT NULL, r.status = 'ACTIVE', m.status,
                       m.created_at, m.assigned_by
                FROM society_memberships m
                JOIN roles r ON r.code = m.role_code
                WHERE m.user_id = ? AND m.society_id = ? AND m.status IN ('ACTIVE', 'PENDING')
                ORDER BY r.sort_order, lower(r.name)
                """, (rs, i) -> new MembershipRow(rs.getString(1), rs.getString(2), RoleType.valueOf(rs.getString(3)),
                rs.getBoolean(4), rs.getBoolean(5), rs.getString(6), instant(rs, "created_at"),
                rs.getObject(8, UUID.class)), userId, societyId);
    }

    /** People holding (or awaiting) the role in the society, by name. {@code like}: a LIKE pattern or null. */
    public List<MemberRow> members(String code, UUID societyId, String like, int limit, long offset) {
        MapSqlParameterSource params = memberParams(code, societyId, like)
                .addValue("limit", limit).addValue("offset", offset);
        return named.query("""
                SELECT u.id, u.name, u.mobile, u.email, m.status, m.created_at, m.assigned_by
                FROM society_memberships m
                JOIN users u ON u.id = m.user_id
                WHERE m.society_id = :society AND m.role_code = :code AND m.status IN ('ACTIVE', 'PENDING')
                """ + nameFilter(like) + " ORDER BY lower(coalesce(u.name, u.mobile)), u.id LIMIT :limit OFFSET :offset",
                params, MEMBER);
    }

    public long countMembers(String code, UUID societyId, String like) {
        Long total = named.queryForObject("""
                SELECT count(*)
                FROM society_memberships m
                JOIN users u ON u.id = m.user_id
                WHERE m.society_id = :society AND m.role_code = :code AND m.status IN ('ACTIVE', 'PENDING')
                """ + nameFilter(like), memberParams(code, societyId, like), Long.class);
        return total == null ? 0 : total;
    }

    /** People holding at least one active staff role in the society (optionally a given role), by name. */
    public List<StaffRow> staff(UUID societyId, String like, String roleCode, int limit, long offset) {
        MapSqlParameterSource params = staffParams(societyId, like, roleCode)
                .addValue("limit", limit).addValue("offset", offset);
        return named.query("SELECT u.id, u.name, u.mobile, u.email FROM users u WHERE " + staffFilter(like, roleCode)
                        + " ORDER BY lower(coalesce(u.name, u.mobile)), u.id LIMIT :limit OFFSET :offset", params,
                (rs, i) -> new StaffRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)));
    }

    public long countStaff(UUID societyId, String like, String roleCode) {
        Long total = named.queryForObject("SELECT count(*) FROM users u WHERE " + staffFilter(like, roleCode),
                staffParams(societyId, like, roleCode), Long.class);
        return total == null ? 0 : total;
    }

    /** The active staff roles of the given users in the society. */
    public Map<UUID, List<StaffRoleRow>> staffRoles(UUID societyId, Collection<UUID> userIds) {
        Map<UUID, List<StaffRoleRow>> result = new LinkedHashMap<>();
        if (userIds.isEmpty()) {
            return result;
        }
        named.query("""
                SELECT m.user_id, r.code, r.name, r.base_type, r.society_id IS NOT NULL, r.status = 'ACTIVE'
                FROM society_memberships m
                JOIN roles r ON r.code = m.role_code
                WHERE m.society_id = :society AND m.user_id IN (:users) AND m.status = 'ACTIVE' AND r.base_type = 'ADMIN'
                ORDER BY r.sort_order, lower(r.name)
                """, new MapSqlParameterSource("society", societyId).addValue("users", userIds), rs -> {
                    UUID userId = rs.getObject(1, UUID.class);
                    result.computeIfAbsent(userId, k -> new ArrayList<>()).add(new StaffRoleRow(userId, rs.getString(2),
                            rs.getString(3), RoleType.valueOf(rs.getString(4)), rs.getBoolean(5), rs.getBoolean(6)));
                });
        return result;
    }

    // ------------------------------------------------------------ society admins

    /** Locks the society row so that changes to its administrators are applied one at a time. */
    public void lockSociety(UUID societyId) {
        jdbc.queryForList("SELECT id FROM societies WHERE id = ? FOR UPDATE", UUID.class, societyId);
    }

    /** Active Society Admins of the society, other than {@code userId}, whose accounts are active. */
    public long otherActiveAdmins(UUID societyId, UUID userId) {
        return count("""
                SELECT count(*) FROM society_memberships m JOIN users u ON u.id = m.user_id
                WHERE m.society_id = ? AND m.role_code = 'SOCIETY_ADMIN' AND m.status = 'ACTIVE' AND u.status = 'ACTIVE'
                  AND m.user_id <> ?""", societyId, userId);
    }

    // -------------------------------------------------------------------- helpers

    private static String nameFilter(String like) {
        return like == null ? "" : " AND (lower(coalesce(u.name, '')) LIKE :q OR u.mobile LIKE :q)";
    }

    private static MapSqlParameterSource memberParams(String code, UUID societyId, String like) {
        MapSqlParameterSource params = new MapSqlParameterSource("code", code).addValue("society", societyId);
        if (like != null) {
            params.addValue("q", like);
        }
        return params;
    }

    private static String staffFilter(String like, String roleCode) {
        return """
                EXISTS (SELECT 1 FROM society_memberships m JOIN roles r ON r.code = m.role_code
                        WHERE m.user_id = u.id AND m.society_id = :society AND m.status = 'ACTIVE'
                          AND r.base_type = 'ADMIN'""" + (roleCode == null ? "" : " AND m.role_code = :role") + ")"
                + nameFilter(like);
    }

    private static MapSqlParameterSource staffParams(UUID societyId, String like, String roleCode) {
        MapSqlParameterSource params = new MapSqlParameterSource("society", societyId);
        if (like != null) {
            params.addValue("q", like);
        }
        if (roleCode != null) {
            params.addValue("role", roleCode);
        }
        return params;
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private boolean exists(String sql, Object... args) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (" + sql + ")", Boolean.class, args));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
