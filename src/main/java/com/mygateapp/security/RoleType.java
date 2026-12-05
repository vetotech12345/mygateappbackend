package com.mygateapp.security;

/**
 * How a role behaves in code ({@code roles.base_type}, V13). Role codes are data; the type decides which detail rows a
 * membership needs and which client the user works in.
 */
public enum RoleType {
    /** Platform-wide (SUPER_ADMIN), granted in {@code user_roles}. */
    PLATFORM,
    /** Society staff using the admin dashboard: SOCIETY_ADMIN, the predefined templates and custom roles. */
    ADMIN,
    /** Gate operations in the mobile app; needs a {@code security_guards} row. */
    GUARD,
    /** Flat occupants in the mobile app; needs a {@code flat_memberships} row. */
    RESIDENT
}
