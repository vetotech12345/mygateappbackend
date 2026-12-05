package com.mygateapp.rbac.service;

import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.rbac.dto.RoleDtos;
import com.mygateapp.rbac.repository.RoleStore;
import com.mygateapp.rbac.repository.RoleStore.RoleRow;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.security.Role;
import com.mygateapp.security.RolePermissionRegistry;
import com.mygateapp.security.RoleType;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * The rules for seeing, changing and handing out roles. Services enforce them; the same checks produce the {@code can}
 * flags the dashboard uses to show buttons.
 *
 * <ul>
 *   <li>Templates (no society) belong to the platform: only {@code PLATFORM_ROLE_MANAGE} edits them, and the four
 *       built-in roles (super admin, society admin, resident, guard) cannot be changed through the API at all.</li>
 *   <li>Custom roles belong to one society ({@code ROLE_MANAGE} there) and do not exist for anyone else (404).</li>
 *   <li>Nobody grants, removes or hands out a permission they do not hold themselves.</li>
 *   <li>Nobody changes their own roles, or a role they hold.</li>
 *   <li>Only staff roles are handed out here: residents and guards have their own flows, and Society Admins are
 *       appointed by the platform.</li>
 * </ul>
 */
@Component
public class RolePolicy {

    static final Set<String> BUILT_IN = Arrays.stream(Role.values()).map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    private final AccessService access;
    private final RolePermissionRegistry registry;
    private final RoleStore store;

    public RolePolicy(AccessService access, RolePermissionRegistry registry, RoleStore store) {
        this.access = access;
        this.registry = registry;
        this.store = store;
    }

    public boolean superAdmin() {
        return access.access().superAdmin();
    }

    /** The society a screen is about, or null for the platform-wide view of a super admin naming no society. */
    public UUID viewScope(UUID explicitSocietyId) {
        Optional<UUID> named = access.requestedSocietyId(explicitSocietyId);
        if (named.isPresent()) {
            return named.get();
        }
        return superAdmin() ? null : access.currentSocietyId();
    }

    public void requireView(UUID societyId) {
        if (societyId == null) {
            access.requirePlatform(Permission.ROLE_VIEW);
        } else {
            access.require(societyId, Permission.ROLE_VIEW);
        }
    }

    /** A role as seen from {@code societyId} (null: platform view). Roles the caller cannot see are not found. */
    public RoleRow visible(String code, UUID societyId) {
        return visible(store.find(code), societyId);
    }

    /** Like {@link #visible(String, UUID)}, and keeps the role from changing until the transaction ends. */
    public RoleRow visibleLocked(String code, UUID societyId) {
        return visible(store.lockShared(code), societyId);
    }

    private RoleRow visible(Optional<RoleRow> found, UUID societyId) {
        RoleRow role = found.orElseThrow(() -> new ApiException(ErrorCode.ROLE_NOT_FOUND));
        boolean seen = role.custom()
                ? (societyId == null ? superAdmin() : role.societyId().equals(societyId))
                : role.type() != RoleType.PLATFORM || superAdmin();
        if (!seen) {
            throw new ApiException(ErrorCode.ROLE_NOT_FOUND);
        }
        return role;
    }

    /** Loads and locks a role about to be changed. Custom roles of other societies are not found. */
    public RoleRow lockForChange(String code) {
        RoleRow role = store.lock(code).orElseThrow(() -> new ApiException(ErrorCode.ROLE_NOT_FOUND));
        if (role.custom()) {
            access.ensureInScope(role.societyId(), ErrorCode.ROLE_NOT_FOUND);
        } else if (role.type() == RoleType.PLATFORM && !superAdmin()) {
            throw new ApiException(ErrorCode.ROLE_NOT_FOUND);
        }
        return role;
    }

    /** Codes of the permissions the caller holds in {@code societyId}; their platform grants when null. */
    public Set<String> callerPermissions(UUID societyId) {
        Set<Permission> held = societyId == null
                ? (superAdmin() ? registry.permissionsOf(Role.SUPER_ADMIN) : Set.of())
                : access.permissionsIn(societyId);
        return held.stream().map(Enum::name).collect(Collectors.toSet());
    }

    /** 403 ROLE_ESCALATION unless the caller holds every one of {@code permissions} in {@code societyId}. */
    public void requireHeld(UUID societyId, Collection<String> permissions) {
        if (!callerPermissions(societyId).containsAll(permissions)) {
            throw new ApiException(ErrorCode.ROLE_ESCALATION);
        }
    }

    /** Why the caller may not edit, (de)activate or delete {@code role}; empty when they may. */
    public Optional<ApiException> changeRefusal(RoleRow role, Set<String> rolePermissions) {
        if (role.type() == RoleType.PLATFORM || BUILT_IN.contains(role.code())) {
            return Optional.of(new ApiException(ErrorCode.ROLE_READ_ONLY, "Built-in roles cannot be changed."));
        }
        if (!role.custom()) {
            if (!access.hasPlatformPermission(Permission.PLATFORM_ROLE_MANAGE)) {
                return Optional.of(new ApiException(ErrorCode.ROLE_READ_ONLY,
                        "Role templates are managed by the platform team. Copy the role to make your own version."));
            }
        } else {
            if (!access.hasPermission(role.societyId(), Permission.ROLE_MANAGE)) {
                return Optional.of(new ApiException(ErrorCode.ACCESS_DENIED));
            }
            if (!superAdmin() && store.holds(access.currentUserId(), role.code())) {
                return Optional.of(new ApiException(ErrorCode.ROLE_SELF_CHANGE));
            }
        }
        if (!callerPermissions(role.custom() ? role.societyId() : null).containsAll(rolePermissions)) {
            return Optional.of(new ApiException(ErrorCode.ROLE_ESCALATION));
        }
        return Optional.empty();
    }

    public void requireChange(RoleRow role, Set<String> rolePermissions) {
        Optional<ApiException> refusal = changeRefusal(role, rolePermissions);
        if (refusal.isPresent()) {
            throw refusal.get();
        }
    }

    /**
     * Why the caller may not give ({@code adding}) or take away a role in {@code societyId}; empty when they may.
     * The target person is checked separately ({@link #requireNotSelf(UUID)}).
     */
    public Optional<ApiException> assignRefusal(String code, RoleType type, boolean active, Set<String> rolePermissions,
                                                UUID societyId, boolean adding) {
        if (!access.hasPermission(societyId, Permission.ROLE_ASSIGN)) {
            return Optional.of(new ApiException(ErrorCode.ACCESS_DENIED));
        }
        if (type != RoleType.ADMIN) {
            return Optional.of(new ApiException(ErrorCode.ROLE_NOT_ASSIGNABLE,
                    "Only staff roles are given here. Residents and guards are added from their own screens."));
        }
        if (Role.SOCIETY_ADMIN.name().equals(code) && !access.hasPlatformPermission(Permission.PLATFORM_ADMIN_MANAGE)) {
            return Optional.of(new ApiException(ErrorCode.ROLE_NOT_ASSIGNABLE,
                    "Society Admins are appointed by the platform team."));
        }
        if (adding && !active) {
            return Optional.of(new ApiException(ErrorCode.ROLE_NOT_ASSIGNABLE, "This role is inactive. Activate it first."));
        }
        if (!callerPermissions(societyId).containsAll(rolePermissions)) {
            return Optional.of(new ApiException(ErrorCode.ROLE_ESCALATION));
        }
        return Optional.empty();
    }

    public void requireAssign(RoleRow role, Set<String> rolePermissions, UUID societyId, boolean adding) {
        Optional<ApiException> refusal = assignRefusal(role.code(), role.type(), role.active(), rolePermissions,
                societyId, adding);
        if (refusal.isPresent()) {
            throw refusal.get();
        }
    }

    public void requireNotSelf(UUID targetUserId) {
        if (access.currentUserId().equals(targetUserId)) {
            throw new ApiException(ErrorCode.ROLE_SELF_CHANGE);
        }
    }

    /**
     * Normalised permission codes for a role of {@code type}. Staff roles take society permissions only; platform and
     * app permissions are refused (the database refuses them too).
     */
    public Set<String> validPermissions(Collection<String> requested, RoleType type, Map<String, String> scopeByCode) {
        Set<String> result = new TreeSet<>();
        for (String raw : requested) {
            String code = raw.trim().toUpperCase(Locale.ROOT);
            String scope = scopeByCode.get(code);
            if (scope == null) {
                throw ApiException.field(ErrorCode.PERMISSION_NOT_FOUND, "permissions", "Unknown permission: " + code);
            }
            if (type != RoleType.ADMIN || !"SOCIETY".equals(scope)) {
                throw ApiException.field(ErrorCode.PERMISSION_NOT_ALLOWED, "permissions",
                        code + " cannot be given to a staff role.");
            }
            result.add(code);
        }
        return result;
    }

    /** The {@code can} flags of a role for the caller, as seen from {@code societyId} (null: platform view). */
    public RoleDtos.RoleActions actions(RoleRow role, Set<String> rolePermissions, UUID societyId) {
        boolean change = changeRefusal(role, rolePermissions).isEmpty();
        boolean delete = change && role.custom() && store.holders(role.code()) == 0;
        boolean duplicate = societyId != null && role.type() == RoleType.ADMIN
                && access.hasPermission(societyId, Permission.ROLE_MANAGE)
                && callerPermissions(societyId).containsAll(rolePermissions);
        boolean assign = societyId != null && assignRefusal(role.code(), role.type(), role.active(), rolePermissions,
                societyId, true).isEmpty();
        return new RoleDtos.RoleActions(change, change, delete, duplicate, assign);
    }
}
