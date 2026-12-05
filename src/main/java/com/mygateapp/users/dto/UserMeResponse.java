package com.mygateapp.users.dto;

import com.mygateapp.common.dto.Refs;
import com.mygateapp.security.GuardPermission;
import com.mygateapp.security.RoleType;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code GET /users/me}. Shape matches the Flutter {@code AppUserDto}: {@code role} is the role for the active society
 * context and the only role the mobile app uses; {@code roles}, {@code memberships} and the permission fields serve the
 * admin dashboard.
 *
 * <p>{@code platformPermissions}: granted to a super admin, valid in every society. {@code societyPermissions}: per
 * society id, the union of the user's active roles there. The effective permissions in society S are the union of both.
 * They only decide what the dashboard shows; the backend checks every request itself.
 */
public record UserMeResponse(
        UUID id,
        String name,
        String mobile,
        String countryCode,
        String email,
        String role,
        List<String> roles,
        String status,
        boolean profileComplete,
        String avatarUrl,
        UUID activeSocietyId,
        ResidentBlock resident,
        GuardBlock guard,
        List<MembershipView> memberships,
        List<String> platformPermissions,
        Map<UUID, List<String>> societyPermissions) {

    public record ResidentBlock(
            Refs.SocietyRef society,
            List<Refs.FlatRef> flats,
            UUID primaryFlatId,
            String occupancy,
            List<FamilyMemberView> familyMembers) {
    }

    public record FamilyMemberView(UUID id, String name, String relation, String mobile) {
    }

    public record GuardBlock(
            UUID id,
            Refs.SocietyRef society,
            Refs.GateRef gate,
            String shift,
            boolean onDuty,
            List<GuardPermission> permissions) {
    }

    /** {@code role} is the role code; {@code roleName} its display name; {@code roleType} its {@link RoleType}. */
    public record MembershipView(UUID societyId, String societyName, String role, String roleName, RoleType roleType,
                                 String status) {
    }
}
