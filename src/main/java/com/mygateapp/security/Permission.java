package com.mygateapp.security;

/**
 * Permissions checked in services, always together with a society scope. Role grants come from the
 * {@code role_permissions} table via {@link RolePermissionRegistry}; the {@code permissions} table places every code on
 * the role-permission matrix (module x action, V13) and V15 split the coarse "manage" codes into one code per operation.
 */
public enum Permission {
    // Platform
    PLATFORM_SOCIETY_CREATE,
    PLATFORM_SOCIETY_STATUS,
    PLATFORM_ADMIN_MANAGE,
    PLATFORM_STATS_VIEW,
    PLATFORM_SETTINGS_MANAGE,
    PLATFORM_USER_STATUS,
    PLATFORM_ROLE_MANAGE,

    // Society details, structure and parking set-up
    SOCIETY_VIEW,
    SOCIETY_UPDATE,
    STRUCTURE_MANAGE,
    PARKING_VIEW,
    PARKING_INVENTORY_MANAGE,
    PARKING_ALLOCATION_MANAGE,
    PARKING_SETTINGS_MANAGE,

    // Roles and people
    ROLE_VIEW,
    ROLE_ASSIGN,
    ROLE_MANAGE,
    RESIDENT_VIEW,
    RESIDENT_CREATE,
    RESIDENT_EDIT,
    /** Ends a residency (move-out). */
    RESIDENT_DELETE,
    /** Approves or rejects requests to join a flat; receives "new resident request" notifications. */
    RESIDENT_APPROVE,
    STAFF_VIEW,
    STAFF_CREATE,
    STAFF_EDIT,
    /** Approves or rejects domestic help registered by residents (V18); receives "to approve" notifications. */
    STAFF_APPROVE,

    // Visitors, deliveries and vehicles
    VISITOR_LOG_VIEW,
    DELIVERY_LOG_VIEW,
    PARKING_LOG_VIEW,
    VEHICLE_VIEW,
    VEHICLE_CREATE,
    VEHICLE_EDIT,
    /** Approves, rejects and suspends vehicle registrations; receives the approval notifications. */
    VEHICLE_APPROVE,

    // Security
    GATE_MANAGE,
    GUARD_VIEW,
    GUARD_CREATE,
    GUARD_EDIT,
    GUARD_ASSIGN,
    /** The office sees every SOS of the society (guards use EMERGENCY_RESPOND in the guard app). */
    EMERGENCY_ALERT_VIEW,
    /** The office acknowledges and resolves an SOS. */
    EMERGENCY_ALERT_MANAGE,
    /** Read-only gate pass and kid exit pass log. */
    GATE_PASS_LOG_VIEW,

    // Finance
    BILL_VIEW,
    BILL_CREATE,
    BILL_PAYMENT_RECORD,
    /** Waiving a bill is a financial approval. */
    BILL_WAIVE,
    /** The late fee policy and the bill reminder schedule (V23): a financial decision, held by those who approve waivers. */
    BILL_SETTINGS_MANAGE,
    PARKING_PAYMENT_RECORD,
    /** Refunds and waivers of parking charges (financial approvals). */
    PARKING_PAYMENT_MANAGE,
    PARKING_RATE_MANAGE,

    // Helpdesk, facilities and communication
    COMPLAINT_VIEW,
    COMPLAINT_EDIT,
    COMPLAINT_ASSIGN,
    AMENITY_VIEW,
    AMENITY_APPROVE,
    AMENITY_MANAGE,
    NOTICE_READ,
    NOTICE_CREATE,
    NOTICE_EDIT,
    NOTICE_DELETE,
    NOTICE_PUBLISH,
    COMMUNITY_VIEW,
    /** Closes polls early and cancels events (with a reason for residents). */
    COMMUNITY_MODERATE,

    // Reports
    REPORT_VIEW,
    /** CSV downloads in the dashboard, built from data the caller may already read. */
    REPORT_EXPORT,
    PARKING_REPORT_VIEW,
    AUDIT_VIEW,

    // Resident app (own flat only)
    FLAT_VIEW_OWN,
    RESIDENT_REQUEST,
    FAMILY_MANAGE,
    VISITOR_INVITE,
    VISITOR_DECIDE,
    VISITOR_VIEW_OWN,
    DELIVERY_DECIDE,
    DELIVERY_VIEW_OWN,
    STAFF_VIEW_OWN,
    /** Add domestic help to own flat (the office approves people new to the society) and remove them (V18). */
    STAFF_REGISTER_OWN,
    COMPLAINT_CREATE,
    COMPLAINT_VIEW_OWN,
    VEHICLE_REGISTER_OWN,
    PARKING_REQUEST,
    PARKING_VIEW_OWN,
    COMMUNITY_PARTICIPATE,
    GATE_PASS_CREATE,
    KID_PASS_CREATE,
    EMERGENCY_RAISE,
    AMENITY_BOOK,
    BILL_VIEW_OWN,

    // Guard app (on duty at an assigned gate)
    GATE_VISITOR_OPERATE,
    GATE_DELIVERY_OPERATE,
    GATE_STAFF_OPERATE,
    GATE_VEHICLE_OPERATE,
    GATE_LOG_VIEW,
    EMERGENCY_RESPOND
}
