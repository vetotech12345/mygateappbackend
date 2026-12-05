package com.mygateapp.rbac.controller;

import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.rbac.dto.RoleDtos;
import com.mygateapp.rbac.service.RoleAssignmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** A person's roles and effective permissions in a society, and the society's staff list (dashboard). */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Roles")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','SOCIETY_STAFF')")
public class StaffAccessController {

    private final RoleAssignmentService assignments;

    public StaffAccessController(RoleAssignmentService assignments) {
        this.assignments = assignments;
    }

    @GetMapping("/staff-members")
    @Operation(summary = "People holding at least one staff role in the society, with those roles (ROLE_VIEW). "
            + "Filter by role code or search name / mobile.")
    public PageResponse<RoleDtos.StaffMember> staff(@RequestParam(required = false) UUID societyId,
                                                    @RequestParam(required = false) String q,
                                                    @RequestParam(required = false) String role,
                                                    @RequestParam(required = false) Integer page,
                                                    @RequestParam(required = false) Integer size) {
        return assignments.staff(societyId, q, role, page, size);
    }

    @GetMapping("/users/{userId}/roles")
    @Operation(summary = "A person's roles in the society (resident, guard and staff), with which ones the caller may "
            + "remove (ROLE_VIEW)")
    public RoleDtos.UserRolesResponse roles(@PathVariable UUID userId, @RequestParam(required = false) UUID societyId) {
        return assignments.userRoles(userId, societyId);
    }

    @PutMapping("/users/{userId}/roles")
    @Operation(summary = "Set a person's staff roles in the society (ROLE_ASSIGN). All or nothing; resident and guard "
            + "memberships are kept. You cannot change your own roles.")
    public RoleDtos.UserRolesResponse setRoles(@PathVariable UUID userId, @RequestParam(required = false) UUID societyId,
                                               @Valid @RequestBody RoleDtos.SetUserRolesRequest request) {
        return assignments.setUserRoles(userId, societyId, request);
    }

    @GetMapping("/users/{userId}/permissions")
    @Operation(summary = "Everything a person may do in the society, with the roles that grant each permission (ROLE_VIEW)")
    public RoleDtos.UserPermissionsResponse permissions(@PathVariable UUID userId,
                                                        @RequestParam(required = false) UUID societyId) {
        return assignments.userPermissions(userId, societyId);
    }
}
