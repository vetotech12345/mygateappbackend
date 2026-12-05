package com.mygateapp.security;

/**
 * The four system roles that code refers to by name. SUPER_ADMIN is platform-wide; the others are held per society
 * (society_memberships). Since V13 role codes are data: templates and custom roles exist only in the {@code roles}
 * table and are handled through their {@link RoleType}.
 */
public enum Role {
    SUPER_ADMIN(RoleType.PLATFORM),
    SOCIETY_ADMIN(RoleType.ADMIN),
    RESIDENT(RoleType.RESIDENT),
    GUARD(RoleType.GUARD);

    private final RoleType type;

    Role(RoleType type) {
        this.type = type;
    }

    public RoleType type() {
        return type;
    }

    public String authority() {
        return "ROLE_" + name();
    }
}
