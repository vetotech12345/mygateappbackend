package com.mygateapp.security;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * In-memory copy of {@code roles} and {@code role_permissions}, keyed by role code, loaded lazily on first use and
 * reloadable. Role codes are data (V13: templates and custom roles); only the permission codes are fixed in
 * {@link Permission}. Call {@link #reloadAfterCommit()} after changing roles or grants; other instances pick the change
 * up with the periodic {@link #refresh()}.
 */
@Component
public class RolePermissionRegistry {

    /** Display and behaviour data of one role. {@code societyId} is set for a society's custom role. */
    public record RoleInfo(String code, String name, RoleType type, boolean active, UUID societyId) {
    }

    private record Snapshot(Map<String, RoleInfo> roles, Map<String, Set<Permission>> grants) {
    }

    private static final Logger log = LoggerFactory.getLogger(RolePermissionRegistry.class);

    private final JdbcTemplate jdbc;
    private volatile Snapshot snapshot;

    public RolePermissionRegistry(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean has(Role role, Permission permission) {
        return has(role.name(), permission);
    }

    public boolean has(String roleCode, Permission permission) {
        return permissionsOf(roleCode).contains(permission);
    }

    public Set<Permission> permissionsOf(Role role) {
        return permissionsOf(role.name());
    }

    public Set<Permission> permissionsOf(String roleCode) {
        return snapshot().grants().getOrDefault(roleCode, Set.of());
    }

    public Optional<RoleInfo> role(String roleCode) {
        return Optional.ofNullable(snapshot().roles().get(roleCode));
    }

    /**
     * Reloads once the current transaction has committed (immediately outside a transaction), so a rolled-back change
     * never reaches the cache.
     */
    public void reloadAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    reload();
                }
            });
        } else {
            reload();
        }
    }

    /** Role changes made through another application instance reach this one within the refresh delay. */
    @Scheduled(fixedDelayString = "${app.rbac.refresh-delay:PT30S}", initialDelayString = "${app.rbac.refresh-delay:PT30S}")
    public void refresh() {
        try {
            reload();
        } catch (RuntimeException ex) {
            log.warn("Could not refresh roles and permissions: {}", ex.getMessage());
        }
    }

    public synchronized void reload() {
        Map<String, RoleInfo> roles = new HashMap<>();
        jdbc.query("SELECT code, name, base_type, status, society_id FROM roles", rs -> {
            String code = rs.getString(1);
            roles.put(code, new RoleInfo(code, rs.getString(2), RoleType.valueOf(rs.getString(3)),
                    "ACTIVE".equals(rs.getString(4)), rs.getObject(5, UUID.class)));
        });
        Map<String, Set<Permission>> loaded = new HashMap<>();
        jdbc.query("SELECT role_code, permission_code FROM role_permissions", rs -> {
            String roleCode = rs.getString(1);
            String permissionCode = rs.getString(2);
            try {
                Permission permission = Permission.valueOf(permissionCode);
                loaded.computeIfAbsent(roleCode, k -> EnumSet.noneOf(Permission.class)).add(permission);
            } catch (IllegalArgumentException ex) {
                log.warn("Ignoring unknown permission grant {} -> {}", roleCode, permissionCode);
            }
        });
        Map<String, Set<Permission>> grants = new HashMap<>();
        loaded.forEach((role, permissions) -> grants.put(role, Set.copyOf(permissions)));
        snapshot = new Snapshot(Map.copyOf(roles), Map.copyOf(grants));
    }

    private Snapshot snapshot() {
        Snapshot current = snapshot;
        if (current == null) {
            reload();
            current = snapshot;
        }
        return current;
    }
}
