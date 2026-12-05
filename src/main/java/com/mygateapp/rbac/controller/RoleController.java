package com.mygateapp.rbac.controller;

import com.mygateapp.common.ActiveStatus;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.StatusRequest;
import com.mygateapp.rbac.dto.RoleDtos;
import com.mygateapp.rbac.service.RoleAssignmentService;
import com.mygateapp.rbac.service.RoleService;
import com.mygateapp.security.RoleType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Configurable roles (dashboard). The society comes from {@code societyId} or {@code X-Society-Id}; super admins naming
 * no society get the platform view of the templates.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Roles", description = "Permission catalogue, role templates, custom roles and who holds them")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','SOCIETY_STAFF')")
public class RoleController {

    private final RoleService roles;
    private final RoleAssignmentService assignments;

    public RoleController(RoleService roles, RoleAssignmentService assignments) {
        this.roles = roles;
        this.assignments = assignments;
    }

    @GetMapping("/permissions")
    @Operation(summary = "Permission catalogue for the matrix: groups → modules → permissions (ROLE_VIEW). "
            + "Platform permissions are listed for super admins only.")
    public RoleDtos.PermissionCatalogResponse permissions(@RequestParam(required = false) UUID societyId) {
        return roles.catalogue(societyId);
    }

    @GetMapping("/roles")
    @Operation(summary = "Roles usable in the society: templates, then the society's custom roles, with permission and "
            + "member counts (ROLE_VIEW). Super admins naming no society see every template platform-wide.")
    public List<RoleDtos.RoleSummary> list(@RequestParam(required = false) UUID societyId,
                                           @RequestParam(required = false) String q,
                                           @RequestParam(required = false) RoleType type,
                                           @RequestParam(required = false) ActiveStatus status) {
        return roles.list(societyId, q, type, status);
    }

    @GetMapping("/roles/{code}")
    @Operation(summary = "A role with its permissions, member count and what the caller may do with it (can.*)")
    public RoleDtos.RoleResponse get(@PathVariable String code, @RequestParam(required = false) UUID societyId) {
        return roles.get(code, societyId);
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a custom staff role in the society (ROLE_MANAGE). Only society permissions the caller "
            + "holds can be included.")
    public RoleDtos.RoleResponse create(@RequestParam(required = false) UUID societyId,
                                        @Valid @RequestBody RoleDtos.CreateRoleRequest request) {
        return roles.create(societyId, request);
    }

    @PutMapping("/roles/{code}")
    @Operation(summary = "Rename a role and replace its permissions. Custom roles: ROLE_MANAGE in their society; "
            + "templates: PLATFORM_ROLE_MANAGE. Built-in roles are read-only.")
    public RoleDtos.RoleResponse update(@PathVariable String code, @Valid @RequestBody RoleDtos.UpdateRoleRequest request) {
        return roles.update(code, request);
    }

    @PatchMapping("/roles/{code}/status")
    @Operation(summary = "Activate or deactivate a role. Members of an inactive role lose its permissions at once.")
    public RoleDtos.RoleResponse changeStatus(@PathVariable String code, @Valid @RequestBody StatusRequest request) {
        return roles.changeStatus(code, request);
    }

    @DeleteMapping("/roles/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a custom role nobody holds (ROLE_IN_USE otherwise). Templates cannot be deleted.")
    public void delete(@PathVariable String code) {
        roles.delete(code);
    }

    @PostMapping("/roles/{code}/duplicate")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Copy a template or custom staff role into a new custom role of the society (ROLE_MANAGE)")
    public RoleDtos.RoleResponse duplicate(@PathVariable String code, @RequestParam(required = false) UUID societyId,
                                           @Valid @RequestBody RoleDtos.DuplicateRoleRequest request) {
        return roles.duplicate(code, societyId, request);
    }

    @GetMapping("/roles/{code}/members")
    @Operation(summary = "People holding the role in the society (ROLE_VIEW); q searches name or mobile")
    public PageResponse<RoleDtos.RoleMember> members(@PathVariable String code,
                                                     @RequestParam(required = false) UUID societyId,
                                                     @RequestParam(required = false) String q,
                                                     @RequestParam(required = false) Integer page,
                                                     @RequestParam(required = false) Integer size) {
        return assignments.members(code, societyId, q, page, size);
    }

    @PostMapping("/roles/{code}/members")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Give a staff role to someone in the society, or to a person by mobile number (ROLE_ASSIGN)")
    public RoleDtos.RoleMember assign(@PathVariable String code, @RequestParam(required = false) UUID societyId,
                                      @Valid @RequestBody RoleDtos.AssignRoleRequest request) {
        return assignments.assign(code, societyId, request);
    }

    @DeleteMapping("/roles/{code}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Take a staff role away (ROLE_ASSIGN). The last active Society Admin cannot be removed.")
    public void remove(@PathVariable String code, @PathVariable UUID userId,
                       @RequestParam(required = false) UUID societyId) {
        assignments.remove(code, userId, societyId);
    }
}
