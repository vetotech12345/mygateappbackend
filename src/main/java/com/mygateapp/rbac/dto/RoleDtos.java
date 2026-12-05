package com.mygateapp.rbac.dto;

import com.mygateapp.security.RoleType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Requests and responses of the role management API (configurable roles). */
public final class RoleDtos {

    private RoleDtos() {
    }

    // ------------------------------------------------------------------ catalogue

    /** The permission matrix: groups of modules with their permissions; {@code actions} are the matrix columns. */
    public record PermissionCatalogResponse(List<String> actions, List<PermissionGroup> groups) {
    }

    public record PermissionGroup(String code, String name, List<PermissionModule> modules) {
    }

    public record PermissionModule(String code, String name, List<PermissionItem> permissions) {
    }

    /**
     * One permission. {@code scope}: PLATFORM (super admin), SOCIETY (staff roles), RESIDENT_APP / GUARD_APP (what the
     * resident and guard roles can do in the mobile app; action USE).
     */
    public record PermissionItem(String code, String action, String scope, String description) {
    }

    // ---------------------------------------------------------------------- roles

    /**
     * {@code system}: a template shipped with the platform; {@code custom}: created by the society ({@code societyId}).
     * {@code memberCount}: active members in the society (platform-wide in the super admin view).
     */
    public record RoleSummary(UUID id, String code, String name, String description, String category, RoleType type,
                              UUID societyId, boolean system, boolean custom, String status, int permissionCount,
                              long memberCount) {
    }

    /** What the caller may do with the role, to show or hide buttons. The server checks again on every request. */
    public record RoleActions(boolean edit, boolean changeStatus, boolean delete, boolean duplicate, boolean assign) {
    }

    public record RoleResponse(UUID id, String code, String name, String description, String category, RoleType type,
                               UUID societyId, boolean system, boolean custom, String status, List<String> permissions,
                               long memberCount, long version, Instant createdAt, Instant updatedAt, RoleActions can) {
    }

    public record CreateRoleRequest(
            @Schema(example = "Gym Committee") @NotBlank(message = "Role name is required")
            @Size(min = 2, max = 80, message = "Keep the name between 2 and 80 characters") String name,
            @Size(max = 200, message = "Keep the description under 200 characters") String description,
            @Schema(example = "[\"SOCIETY_VIEW\", \"AMENITY_MANAGE\"]")
            @NotNull(message = "Choose the permissions") @Size(max = 100, message = "Choose at most 100 permissions")
            Set<@NotBlank String> permissions) {
    }

    public record UpdateRoleRequest(
            @NotBlank(message = "Role name is required")
            @Size(min = 2, max = 80, message = "Keep the name between 2 and 80 characters") String name,
            @Size(max = 200, message = "Keep the description under 200 characters") String description,
            @NotNull(message = "Choose the permissions") @Size(max = 100, message = "Choose at most 100 permissions")
            Set<@NotBlank String> permissions,
            @Schema(description = "Version from the last read; a stale version is refused with CONCURRENT_UPDATE")
            Long version) {
    }

    public record DuplicateRoleRequest(
            @Schema(example = "Treasurer (no rates)") @NotBlank(message = "Role name is required")
            @Size(min = 2, max = 80, message = "Keep the name between 2 and 80 characters") String name,
            @Size(max = 200, message = "Keep the description under 200 characters") String description) {
    }

    // -------------------------------------------------------------------- members

    public record RoleMember(UUID userId, String name, String mobile, String email, String status, Instant since,
                             UUID assignedBy) {
    }

    /**
     * Who gets the role: {@code userId} of someone already in the society, or a person identified by mobile number
     * (an account is created when the number is new).
     */
    public record AssignRoleRequest(
            UUID userId,
            @Size(min = 2, max = 60, message = "Name must be 2-60 characters") String name,
            @Schema(example = "9876500150") String mobile,
            @Schema(example = "+91") String countryCode,
            @Email(message = "Enter a valid email address") @Size(max = 254) String email) {
    }

    public record RoleRef(String code, String name, RoleType type, boolean custom, boolean active) {
    }

    /** Someone holding at least one staff role in the society. */
    public record StaffMember(UUID userId, String name, String mobile, String email, List<RoleRef> roles) {
    }

    // ---------------------------------------------------------------------- users

    /** {@code removable}: the caller may take this role away (staff roles only). */
    public record UserRole(String code, String name, RoleType type, boolean custom, boolean roleActive, String status,
                           Instant since, UUID assignedBy, boolean removable) {
    }

    /**
     * {@code assignable}: active staff roles the person does not hold yet and the caller may give them (empty when
     * the caller looks at their own roles).
     */
    public record UserRolesResponse(UUID userId, String name, String mobile, UUID societyId, boolean superAdmin,
                                    List<UserRole> roles, List<RoleRef> assignable) {
    }

    public record SetUserRolesRequest(
            @Schema(description = "Every staff role the person should hold in the society. Resident and guard "
                    + "memberships are not affected.", example = "[\"TREASURER\"]")
            @NotNull(message = "roles is required") @Size(max = 20, message = "Choose at most 20 roles")
            Set<@NotBlank String> roles) {
    }

    /** {@code grantedBy}: names of the person's roles that give this permission. */
    public record EffectivePermission(String code, String module, String action, List<String> grantedBy) {
    }

    public record UserPermissionsResponse(UUID userId, UUID societyId, List<EffectivePermission> permissions) {
    }
}
