package com.mygateapp.rbac.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.rbac.dto.RoleDtos;
import com.mygateapp.rbac.repository.RoleStore;
import com.mygateapp.rbac.repository.RoleStore.MembershipRow;
import com.mygateapp.rbac.repository.RoleStore.PermissionRow;
import com.mygateapp.rbac.repository.RoleStore.RoleRow;
import com.mygateapp.rbac.repository.RoleStore.StaffRow;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.security.Role;
import com.mygateapp.security.RoleType;
import com.mygateapp.society.entity.SocietyMembership;
import com.mygateapp.society.repository.SocietyMembershipRepository;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import com.mygateapp.users.service.UserService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Who holds which role in a society: role members, giving and taking away staff roles, and a person's roles and
 * effective permissions. Memberships are read on every request, so changes apply to the next request of that person.
 */
@Service
public class RoleAssignmentService {

    private final RoleStore store;
    private final RolePolicy policy;
    private final AccessService access;
    private final SocietyMembershipRepository memberships;
    private final UserRepository users;
    private final UserService userService;
    private final SocietyAdminGuard adminGuard;
    private final AuditService audit;

    public RoleAssignmentService(RoleStore store, RolePolicy policy, AccessService access,
                                 SocietyMembershipRepository memberships, UserRepository users, UserService userService,
                                 SocietyAdminGuard adminGuard, AuditService audit) {
        this.store = store;
        this.policy = policy;
        this.access = access;
        this.memberships = memberships;
        this.users = users;
        this.userService = userService;
        this.adminGuard = adminGuard;
        this.audit = audit;
    }

    // -------------------------------------------------------------- role members

    @Transactional(readOnly = true)
    public PageResponse<RoleDtos.RoleMember> members(String code, UUID societyParam, String q, Integer page, Integer size) {
        UUID societyId = access.resolveSocietyId(societyParam);
        access.require(societyId, Permission.ROLE_VIEW);
        policy.visible(code, societyId);
        Pageable pageable = Pages.of(page, size);
        String like = Strings.likePattern(q);
        List<RoleDtos.RoleMember> items = store.members(code, societyId, like, pageable.getPageSize(), pageable.getOffset())
                .stream()
                .map(m -> new RoleDtos.RoleMember(m.userId(), m.name(), m.mobile(), m.email(), m.status(), m.since(),
                        m.assignedBy()))
                .toList();
        return PageResponse.of(items, pageable.getPageNumber(), pageable.getPageSize(),
                store.countMembers(code, societyId, like));
    }

    @Transactional
    public RoleDtos.RoleMember assign(String code, UUID societyParam, RoleDtos.AssignRoleRequest request) {
        UUID societyId = access.resolveSocietyId(societyParam);
        RoleRow role = policy.visibleLocked(code, societyId);
        policy.requireAssign(role, store.grants(code), societyId, true);
        User user = target(societyId, request);
        policy.requireNotSelf(user.getId());
        SocietyMembership membership = give(societyId, user, role);
        return new RoleDtos.RoleMember(user.getId(), user.getName(), user.getMobile(), user.getEmail(),
                membership.getStatus().name(), membership.getCreatedAt(), membership.getAssignedBy());
    }

    @Transactional
    public void remove(String code, UUID userId, UUID societyParam) {
        UUID societyId = access.resolveSocietyId(societyParam);
        RoleRow role = policy.visibleLocked(code, societyId);
        policy.requireAssign(role, store.grants(code), societyId, false);
        policy.requireNotSelf(userId);
        SocietyMembership membership = memberships.findBySocietyIdAndUserIdAndRoleCode(societyId, userId, code)
                .filter(m -> m.getStatus() != SocietyMembership.Status.INACTIVE)
                .orElseThrow(() -> new ApiException(ErrorCode.USER_NOT_FOUND, "This person does not have this role."));
        take(societyId, userFor(userId), role, membership);
    }

    // ---------------------------------------------------------------- people

    /** Everyone holding at least one staff role in the society, with those roles. */
    @Transactional(readOnly = true)
    public PageResponse<RoleDtos.StaffMember> staff(UUID societyParam, String q, String roleCode, Integer page,
                                                    Integer size) {
        UUID societyId = access.resolveSocietyId(societyParam);
        access.require(societyId, Permission.ROLE_VIEW);
        Pageable pageable = Pages.of(page, size);
        String like = Strings.likePattern(q);
        String role = Strings.trimToNull(roleCode) == null ? null : roleCode.trim().toUpperCase(Locale.ROOT);
        List<StaffRow> rows = store.staff(societyId, like, role, pageable.getPageSize(), pageable.getOffset());
        Map<UUID, List<RoleStore.StaffRoleRow>> roles = store.staffRoles(societyId,
                rows.stream().map(StaffRow::userId).toList());
        List<RoleDtos.StaffMember> items = rows.stream()
                .map(r -> new RoleDtos.StaffMember(r.userId(), r.name(), r.mobile(), r.email(),
                        roles.getOrDefault(r.userId(), List.of()).stream()
                                .map(s -> new RoleDtos.RoleRef(s.code(), s.name(), s.type(), s.custom(), s.active()))
                                .toList()))
                .toList();
        return PageResponse.of(items, pageable.getPageNumber(), pageable.getPageSize(),
                store.countStaff(societyId, like, role));
    }

    @Transactional(readOnly = true)
    public RoleDtos.UserRolesResponse userRoles(UUID userId, UUID societyParam) {
        UUID societyId = access.resolveSocietyId(societyParam);
        access.require(societyId, Permission.ROLE_VIEW);
        return userRolesResponse(memberOf(userId, societyId), societyId);
    }

    /**
     * Makes {@code request.roles()} the person's complete set of staff roles in the society. Every change is checked
     * before anything is written, so the update applies fully or not at all.
     */
    @Transactional
    public RoleDtos.UserRolesResponse setUserRoles(UUID userId, UUID societyParam, RoleDtos.SetUserRolesRequest request) {
        UUID societyId = access.resolveSocietyId(societyParam);
        access.require(societyId, Permission.ROLE_ASSIGN);
        User user = memberOf(userId, societyId);
        policy.requireNotSelf(userId);

        Map<String, MembershipRow> current = new HashMap<>();
        store.memberships(userId, societyId).stream()
                .filter(m -> m.type() == RoleType.ADMIN && "ACTIVE".equals(m.status()))
                .forEach(m -> current.put(m.roleCode(), m));
        Set<String> wanted = new TreeSet<>();
        request.roles().forEach(code -> wanted.add(code.trim().toUpperCase(Locale.ROOT)));
        Set<String> added = new TreeSet<>(wanted);
        added.removeAll(current.keySet());
        Set<String> removed = new TreeSet<>(current.keySet());
        removed.removeAll(wanted);

        Map<String, RoleRow> roles = new LinkedHashMap<>();
        for (String code : added) {
            RoleRow role = policy.visibleLocked(code, societyId);
            policy.requireAssign(role, store.grants(code), societyId, true);
            roles.put(code, role);
        }
        for (String code : removed) {
            RoleRow role = policy.visibleLocked(code, societyId);
            policy.requireAssign(role, store.grants(code), societyId, false);
            roles.put(code, role);
        }
        for (String code : removed) {
            SocietyMembership membership = memberships.findBySocietyIdAndUserIdAndRoleCode(societyId, userId, code)
                    .orElseThrow();
            take(societyId, user, roles.get(code), membership);
        }
        for (String code : added) {
            give(societyId, user, roles.get(code));
        }
        return userRolesResponse(user, societyId);
    }

    /** Everything the person may do in the society, with the roles that give each permission. */
    @Transactional(readOnly = true)
    public RoleDtos.UserPermissionsResponse userPermissions(UUID userId, UUID societyParam) {
        UUID societyId = access.resolveSocietyId(societyParam);
        access.require(societyId, Permission.ROLE_VIEW);
        memberOf(userId, societyId);

        Map<String, List<String>> grantedBy = new HashMap<>();
        for (MembershipRow m : store.memberships(userId, societyId)) {
            if ("ACTIVE".equals(m.status()) && m.roleActive()) {
                store.grants(m.roleCode()).forEach(p -> grantedBy.computeIfAbsent(p, k -> new ArrayList<>()).add(m.roleName()));
            }
        }
        if (store.isSuperAdmin(userId)) {
            String name = store.find(Role.SUPER_ADMIN.name()).map(RoleRow::name).orElse("Super Admin");
            store.grants(Role.SUPER_ADMIN.name())
                    .forEach(p -> grantedBy.computeIfAbsent(p, k -> new ArrayList<>()).add(name));
        }
        List<RoleDtos.EffectivePermission> permissions = new ArrayList<>();
        for (PermissionRow p : store.catalogue()) {
            List<String> sources = grantedBy.get(p.code());
            if (sources != null) {
                permissions.add(new RoleDtos.EffectivePermission(p.code(), p.moduleCode(), p.action(), List.copyOf(sources)));
            }
        }
        return new RoleDtos.UserPermissionsResponse(userId, societyId, permissions);
    }

    // -------------------------------------------------------------------- helpers

    private SocietyMembership give(UUID societyId, User user, RoleRow role) {
        SocietyMembership membership = memberships.findBySocietyIdAndUserIdAndRoleCode(societyId, user.getId(), role.code())
                .orElseGet(() -> {
                    SocietyMembership created = new SocietyMembership();
                    created.setSocietyId(societyId);
                    created.setUserId(user.getId());
                    created.setRoleCode(role.code());
                    return created;
                });
        if (membership.getStatus() == SocietyMembership.Status.ACTIVE) {
            return membership;
        }
        membership.setStatus(SocietyMembership.Status.ACTIVE);
        membership.setAssignedBy(access.currentUserId());
        SocietyMembership saved = memberships.saveAndFlush(membership);
        audit.record(societyId, "ROLE_ASSIGNED", "USER", user.getId(), role.name() + " given to " + user.displayName(),
                Map.of("role", role.code(), "roleName", role.name()));
        return saved;
    }

    private void take(UUID societyId, User user, RoleRow role, SocietyMembership membership) {
        if (Role.SOCIETY_ADMIN.name().equals(role.code()) && membership.getStatus() == SocietyMembership.Status.ACTIVE) {
            adminGuard.ensureAnotherAdmin(societyId, user.getId());
        }
        membership.setStatus(SocietyMembership.Status.INACTIVE);
        // Flushed now: the responses and guards read memberships with SQL in the same transaction.
        memberships.saveAndFlush(membership);
        audit.record(societyId, "ROLE_REMOVED", "USER", user.getId(), role.name() + " removed from " + user.displayName(),
                Map.of("role", role.code(), "roleName", role.name()));
    }

    /** The person getting a role: someone already in the society, or a person identified by mobile number. */
    private User target(UUID societyId, RoleDtos.AssignRoleRequest request) {
        if (request.userId() != null) {
            return memberOf(request.userId(), societyId);
        }
        if (Strings.trimToNull(request.mobile()) == null) {
            throw ApiException.field("mobile", "Choose a person or enter their mobile number.");
        }
        return userService.findOrCreate(request.countryCode(), request.mobile(), request.name(), request.email());
    }

    /** A person with a membership (current or past) in the society; anyone else is not found. */
    private User memberOf(UUID userId, UUID societyId) {
        if (!store.belongsTo(userId, societyId)) {
            throw new ApiException(ErrorCode.USER_NOT_FOUND);
        }
        return userFor(userId);
    }

    private User userFor(UUID userId) {
        return users.findById(userId).orElseThrow(() -> new ApiException(ErrorCode.USER_NOT_FOUND));
    }

    private RoleDtos.UserRolesResponse userRolesResponse(User user, UUID societyId) {
        boolean self = user.getId().equals(access.currentUserId());
        List<MembershipRow> held = store.memberships(user.getId(), societyId);
        List<RoleDtos.UserRole> roles = held.stream()
                .map(m -> new RoleDtos.UserRole(m.roleCode(), m.roleName(), m.type(), m.custom(), m.roleActive(),
                        m.status(), m.since(), m.assignedBy(), !self && policy.assignRefusal(m.roleCode(), m.type(),
                        m.roleActive(), store.grants(m.roleCode()), societyId, false).isEmpty()))
                .toList();
        return new RoleDtos.UserRolesResponse(user.getId(), user.getName(), user.getMobile(), societyId,
                store.isSuperAdmin(user.getId()), roles, self ? List.of() : assignable(held, societyId));
    }

    /** Active staff roles the person does not hold yet and the caller may give (same checks as {@link #assign}). */
    private List<RoleDtos.RoleRef> assignable(List<MembershipRow> held, UUID societyId) {
        Set<String> holding = new TreeSet<>();
        held.stream().filter(m -> "ACTIVE".equals(m.status())).forEach(m -> holding.add(m.roleCode()));
        List<RoleRow> candidates = store.available(societyId).stream()
                .filter(r -> r.type() == RoleType.ADMIN && r.active() && !holding.contains(r.code()))
                .toList();
        Map<String, Set<String>> grants = store.grants(candidates.stream().map(RoleRow::code).toList());
        return candidates.stream()
                .filter(r -> policy.assignRefusal(r.code(), r.type(), true, grants.getOrDefault(r.code(), Set.of()),
                        societyId, true).isEmpty())
                .map(r -> new RoleDtos.RoleRef(r.code(), r.name(), r.type(), r.custom(), true))
                .toList();
    }
}
