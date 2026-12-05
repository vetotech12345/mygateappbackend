package com.mygateapp.rbac.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.common.ActiveStatus;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.StatusRequest;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.rbac.dto.RoleDtos;
import com.mygateapp.rbac.repository.RoleStore;
import com.mygateapp.rbac.repository.RoleStore.PermissionRow;
import com.mygateapp.rbac.repository.RoleStore.RoleRow;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.security.RolePermissionRegistry;
import com.mygateapp.security.RoleType;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Role templates and custom roles: the permission catalogue, listing, and creating / editing / (de)activating /
 * deleting / copying roles. Every change is audited and reaches the permission cache when the transaction commits.
 */
@Service
public class RoleService {

    static final int MAX_CUSTOM_ROLES = 50;
    /** Matrix columns, in display order. USE is the single action of the mobile app permissions. */
    static final List<String> ACTIONS = List.of("VIEW", "CREATE", "EDIT", "DELETE", "APPROVE", "EXPORT", "ASSIGN",
            "MANAGE", "USE");
    private static final char[] CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();

    private final RoleStore store;
    private final RolePolicy policy;
    private final AccessService access;
    private final RolePermissionRegistry registry;
    private final AuditService audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public RoleService(RoleStore store, RolePolicy policy, AccessService access, RolePermissionRegistry registry,
                       AuditService audit, Clock clock) {
        this.store = store;
        this.policy = policy;
        this.access = access;
        this.registry = registry;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ catalogue

    @Transactional(readOnly = true)
    public RoleDtos.PermissionCatalogResponse catalogue(UUID societyParam) {
        UUID societyId = policy.viewScope(societyParam);
        policy.requireView(societyId);
        boolean platform = policy.superAdmin();

        record ModuleKey(String group, String groupName, String code, String name) {
        }
        Map<ModuleKey, List<RoleDtos.PermissionItem>> modules = new LinkedHashMap<>();
        for (PermissionRow p : store.catalogue()) {
            if ("PLATFORM".equals(p.scope()) && !platform) {
                continue;
            }
            modules.computeIfAbsent(new ModuleKey(p.groupCode(), p.groupName(), p.moduleCode(), p.moduleName()),
                    k -> new ArrayList<>()).add(new RoleDtos.PermissionItem(p.code(), p.action(), p.scope(), p.description()));
        }
        Map<String, RoleDtos.PermissionGroup> groups = new LinkedHashMap<>();
        modules.forEach((key, items) -> groups.computeIfAbsent(key.group(),
                        g -> new RoleDtos.PermissionGroup(g, key.groupName(), new ArrayList<>()))
                .modules().add(new RoleDtos.PermissionModule(key.code(), key.name(), List.copyOf(items))));
        return new RoleDtos.PermissionCatalogResponse(ACTIONS, List.copyOf(groups.values()));
    }

    // ---------------------------------------------------------------------- reads

    @Transactional(readOnly = true)
    public List<RoleDtos.RoleSummary> list(UUID societyParam, String q, RoleType type, ActiveStatus status) {
        UUID societyId = policy.viewScope(societyParam);
        policy.requireView(societyId);
        String needle = Strings.trimToNull(q) == null ? null : q.trim().toLowerCase(Locale.ROOT);
        Map<String, Integer> permissionCounts = store.grantCounts();
        Map<String, Long> memberCounts = store.memberCounts(societyId);
        return store.available(societyId).stream()
                .filter(r -> type == null || r.type() == type)
                .filter(r -> status == null || r.status().equals(status.name()))
                .filter(r -> needle == null || r.name().toLowerCase(Locale.ROOT).contains(needle)
                        || r.code().toLowerCase(Locale.ROOT).contains(needle))
                .map(r -> new RoleDtos.RoleSummary(r.id(), r.code(), r.name(), r.description(), r.category(), r.type(),
                        r.societyId(), r.system(), r.custom(), r.status(), permissionCounts.getOrDefault(r.code(), 0),
                        memberCounts.getOrDefault(r.code(), 0L)))
                .toList();
    }

    @Transactional(readOnly = true)
    public RoleDtos.RoleResponse get(String code, UUID societyParam) {
        UUID societyId = policy.viewScope(societyParam);
        policy.requireView(societyId);
        return response(policy.visible(code, societyId), societyId);
    }

    // --------------------------------------------------------------------- writes

    @Transactional
    public RoleDtos.RoleResponse create(UUID societyParam, RoleDtos.CreateRoleRequest request) {
        UUID societyId = access.resolveSocietyId(societyParam);
        access.require(societyId, Permission.ROLE_MANAGE);
        Set<String> permissions = policy.validPermissions(request.permissions(), RoleType.ADMIN, scopes());
        return createCustom(societyId, request.name(), request.description(), permissions, null);
    }

    /** A new custom role of the society with the permissions of {@code code} (a template or another custom role). */
    @Transactional
    public RoleDtos.RoleResponse duplicate(String code, UUID societyParam, RoleDtos.DuplicateRoleRequest request) {
        UUID societyId = access.resolveSocietyId(societyParam);
        access.require(societyId, Permission.ROLE_MANAGE);
        RoleRow source = policy.visible(code, societyId);
        if (source.type() != RoleType.ADMIN) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Only staff roles can be copied.");
        }
        String description = Strings.trimToNull(request.description()) == null ? source.description() : request.description();
        return createCustom(societyId, request.name(), description, store.grants(code), source);
    }

    @Transactional
    public RoleDtos.RoleResponse update(String code, RoleDtos.UpdateRoleRequest request) {
        RoleRow role = policy.lockForChange(code);
        Set<String> current = store.grants(code);
        policy.requireChange(role, current);
        if (request.version() != null && request.version() != role.version()) {
            throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        }
        Set<String> wanted = policy.validPermissions(request.permissions(), role.type(), scopes());
        Set<String> added = minus(wanted, current);
        Set<String> removed = minus(current, wanted);
        UUID auditScope = role.custom() ? role.societyId() : null;
        // Removed permissions are a subset of the role's, which the caller holds (checked above).
        policy.requireHeld(auditScope, added);

        String name = name(request.name());
        String description = description(request.description());
        if (!name.equalsIgnoreCase(role.name()) && store.nameTaken(name, role.societyId(), role.code())) {
            throw ApiException.field(ErrorCode.ROLE_NAME_TAKEN, "name", ErrorCode.ROLE_NAME_TAKEN.defaultMessage());
        }
        boolean renamed = !name.equals(role.name());
        if (!renamed && description.equals(role.description()) && added.isEmpty() && removed.isEmpty()) {
            return response(role, responseScope(role));
        }

        Instant now = clock.instant();
        UUID actor = access.currentUserId();
        store.update(code, name, description, actor, now);
        store.revoke(code, removed);
        store.grant(code, added, actor, now);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("code", code);
        if (renamed) {
            details.put("name", Map.of("from", role.name(), "to", name));
        }
        if (!description.equals(role.description())) {
            details.put("description", Map.of("from", role.description(), "to", description));
        }
        details.put("added", List.copyOf(added));
        details.put("removed", List.copyOf(removed));
        audit.record(auditScope, "ROLE_UPDATED", "ROLE", role.id(), "Role " + name + " updated" + changeSummary(added, removed),
                details);
        registry.reloadAfterCommit();
        return response(store.find(code).orElseThrow(), responseScope(role));
    }

    @Transactional
    public RoleDtos.RoleResponse changeStatus(String code, StatusRequest request) {
        RoleRow role = policy.lockForChange(code);
        policy.requireChange(role, store.grants(code));
        String status = request.status().name();
        if (!status.equals(role.status())) {
            store.updateStatus(code, status, access.currentUserId(), clock.instant());
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("code", code);
            details.put("from", role.status());
            details.put("to", status);
            if (Strings.trimToNull(request.reason()) != null) {
                details.put("reason", request.reason().trim());
            }
            audit.record(role.custom() ? role.societyId() : null, "ROLE_STATUS_CHANGED", "ROLE", role.id(),
                    "Role " + role.name() + (request.status() == ActiveStatus.ACTIVE ? " activated" : " deactivated"),
                    details);
            registry.reloadAfterCommit();
        }
        return response(store.find(code).orElseThrow(), responseScope(role));
    }

    @Transactional
    public void delete(String code) {
        RoleRow role = policy.lockForChange(code);
        if (!role.custom()) {
            throw new ApiException(ErrorCode.ROLE_READ_ONLY,
                    "Built-in roles and templates cannot be deleted. Deactivate the role instead.");
        }
        Set<String> permissions = store.grants(code);
        policy.requireChange(role, permissions);
        if (store.holders(code) > 0) {
            throw new ApiException(ErrorCode.ROLE_IN_USE);
        }
        store.delete(code);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("code", code);
        details.put("name", role.name());
        details.put("permissions", List.copyOf(permissions));
        audit.record(role.societyId(), "ROLE_DELETED", "ROLE", role.id(), "Role " + role.name() + " deleted", details);
        registry.reloadAfterCommit();
    }

    // -------------------------------------------------------------------- helpers

    private RoleDtos.RoleResponse createCustom(UUID societyId, String rawName, String rawDescription,
                                               Set<String> permissions, RoleRow source) {
        policy.requireHeld(societyId, permissions);
        if (store.countCustom(societyId) >= MAX_CUSTOM_ROLES) {
            throw new ApiException(ErrorCode.ROLE_LIMIT);
        }
        String name = name(rawName);
        if (store.nameTaken(name, societyId, null)) {
            throw ApiException.field(ErrorCode.ROLE_NAME_TAKEN, "name", ErrorCode.ROLE_NAME_TAKEN.defaultMessage());
        }
        String code = newCode();
        Instant now = clock.instant();
        UUID actor = access.currentUserId();
        store.insertCustom(code, name, description(rawDescription), societyId, actor, now);
        store.grant(code, permissions, actor, now);
        RoleRow role = store.find(code).orElseThrow();

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("code", code);
        details.put("permissions", List.copyOf(new TreeSet<>(permissions)));
        if (source != null) {
            details.put("copiedFrom", source.code());
        }
        audit.record(societyId, source == null ? "ROLE_CREATED" : "ROLE_DUPLICATED", "ROLE", role.id(),
                source == null ? "Role " + name + " created" : "Role " + name + " created from " + source.name(), details);
        registry.reloadAfterCommit();
        return response(role, societyId);
    }

    RoleDtos.RoleResponse response(RoleRow role, UUID societyId) {
        Set<String> permissions = store.grants(role.code());
        return new RoleDtos.RoleResponse(role.id(), role.code(), role.name(), role.description(), role.category(),
                role.type(), role.societyId(), role.system(), role.custom(), role.status(), List.copyOf(permissions),
                store.memberCount(role.code(), societyId), role.version(), role.createdAt(), role.updatedAt(),
                policy.actions(role, permissions, societyId));
    }

    /** Custom roles are shown in their society; templates in the society the request names, if any. */
    private UUID responseScope(RoleRow role) {
        return role.custom() ? role.societyId() : access.requestedSocietyId(null).orElse(null);
    }

    private Map<String, String> scopes() {
        return store.catalogue().stream().collect(Collectors.toMap(PermissionRow::code, PermissionRow::scope));
    }

    private String newCode() {
        StringBuilder code = new StringBuilder("CR_");
        for (int i = 0; i < 10; i++) {
            code.append(CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)]);
        }
        return code.toString();
    }

    private static String name(String raw) {
        return raw.trim().replaceAll("\\s+", " ");
    }

    private static String description(String raw) {
        String trimmed = Strings.trimToNull(raw);
        return trimmed == null ? "" : trimmed;
    }

    private static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> result = new TreeSet<>(a);
        result.removeAll(b);
        return result;
    }

    private static String changeSummary(Set<String> added, Set<String> removed) {
        if (added.isEmpty() && removed.isEmpty()) {
            return "";
        }
        return " (" + added.size() + " permission(s) added, " + removed.size() + " removed)";
    }
}
