-- Configurable role-based access control, step 1: role templates and a module x action permission catalog.
--
-- roles
--   The four original codes keep their meaning, so existing memberships, access tokens and the mobile app are
--   unaffected. base_type says how a role behaves in code:
--     PLATFORM  platform-wide (SUPER_ADMIN, granted in user_roles)
--     ADMIN     society staff using the admin dashboard (SOCIETY_ADMIN, the new templates and custom roles)
--     GUARD     gate operations; the membership is created together with a security_guards row
--     RESIDENT  flat occupants; owner / tenant is flat_memberships.occupancy_type, not a separate role
--   society_id NULL = global template (managed by the platform); set = custom role of that one society.
--   Family members, domestic help, vendors and service providers have no login yet, so they get no role.
--
-- permissions
--   Every permission sits on the role-permission matrix as module (row) x action (column). Permissions used only
--   inside the resident or guard mobile app (scope RESIDENT_APP / GUARD_APP, action USE) are listed separately.
--   The new templates reuse the existing permission codes; finer codes (create / edit / delete / approve / export
--   per module) follow in a later migration.
--
-- Guards in the database (not only in the service layer):
--   * platform permissions can be granted to platform roles only; app permissions only to their app's role type
--   * a society membership can hold a society role only, and a custom role only in its own society

-- ------------------------------------------------------------------------------------------- permission modules

CREATE TABLE permission_modules (
    code       varchar(40) PRIMARY KEY,
    name       varchar(80) NOT NULL,
    group_code varchar(40) NOT NULL,
    group_name varchar(80) NOT NULL,
    sort_order integer     NOT NULL
);

INSERT INTO permission_modules (code, name, group_code, group_name, sort_order) VALUES
    ('PLATFORM_SOCIETIES', 'Societies',                          'PLATFORM',            'Platform',              10),
    ('PLATFORM_ADMINS',    'Society administrators',             'PLATFORM',            'Platform',              20),
    ('PLATFORM_USERS',     'User accounts',                      'PLATFORM',            'Platform',              30),
    ('PLATFORM_ROLES',     'Role templates',                     'PLATFORM',            'Platform',              40),
    ('PLATFORM_REPORTS',   'Platform statistics',                'PLATFORM',            'Platform',              50),
    ('PLATFORM_SETTINGS',  'Platform settings',                  'PLATFORM',            'Platform',              60),
    ('SOCIETY_DETAILS',    'Society details & configuration',    'SOCIETY_MANAGEMENT',  'Society Management',   110),
    ('TOWERS_FLATS',       'Towers, wings & flats',              'SOCIETY_MANAGEMENT',  'Society Management',   120),
    ('PARKING',            'Parking',                            'SOCIETY_MANAGEMENT',  'Society Management',   130),
    ('ROLES',              'Roles & permissions',                'USER_MANAGEMENT',     'User Management',      210),
    ('RESIDENTS',          'Residents (owners, tenants, family)', 'USER_MANAGEMENT',    'User Management',      220),
    ('DOMESTIC_HELP',      'Domestic help',                      'USER_MANAGEMENT',     'User Management',      230),
    ('VISITORS',           'Visitors',                           'VISITOR_MANAGEMENT',  'Visitor Management',   310),
    ('DELIVERIES',         'Deliveries',                         'VISITOR_MANAGEMENT',  'Visitor Management',   320),
    ('VEHICLE_ENTRY',      'Vehicle entry & parking sessions',   'VISITOR_MANAGEMENT',  'Visitor Management',   330),
    ('VEHICLES',           'Vehicle registry',                   'VISITOR_MANAGEMENT',  'Visitor Management',   340),
    ('GATES',              'Gates',                              'SECURITY_MANAGEMENT', 'Security Management',  410),
    ('SECURITY_GUARDS',    'Security guards',                    'SECURITY_MANAGEMENT', 'Security Management',  420),
    ('EMERGENCY_ALERTS',   'Emergency alerts',                   'SECURITY_MANAGEMENT', 'Security Management',  430),
    ('MAINTENANCE_BILLS',  'Maintenance bills & payments',       'FINANCE',             'Finance & Accounting', 510),
    ('PARKING_PAYMENTS',   'Parking rates & payments',           'FINANCE',             'Finance & Accounting', 520),
    ('COMPLAINTS',         'Complaints',                         'HELPDESK',            'Helpdesk Management',  610),
    ('AMENITIES',          'Amenities & bookings',               'FACILITY',            'Facility Management',  710),
    ('NOTICES',            'Notices & announcements',            'COMMUNICATION',       'Communication',        810),
    ('SOCIETY_REPORTS',    'Society dashboard & reports',        'REPORTS',             'Reports & Analytics',  910),
    ('PARKING_REPORTS',    'Parking reports',                    'REPORTS',             'Reports & Analytics',  920),
    ('AUDIT_LOGS',         'Audit log',                          'REPORTS',             'Reports & Analytics',  930),
    ('RESIDENT_APP',       'Resident app',                       'MOBILE_APP',          'Mobile app',          1010),
    ('GUARD_APP',          'Guard app',                          'MOBILE_APP',          'Mobile app',          1020);

-- ---------------------------------------------------------------------------------------------------- permissions

INSERT INTO permissions (code, description) VALUES
    ('ROLE_VIEW',            'View roles, their permissions and the users holding them'),
    ('ROLE_MANAGE',          'Create, edit, duplicate and delete the society''s custom roles'),
    ('ROLE_ASSIGN',          'Assign and remove administrative roles of society users'),
    ('PLATFORM_ROLE_MANAGE', 'Create and edit the global role templates');

ALTER TABLE permissions
    ADD COLUMN module_code varchar(40) REFERENCES permission_modules (code),
    ADD COLUMN action      varchar(20),
    ADD COLUMN scope       varchar(20),
    ADD COLUMN sort_order  integer NOT NULL DEFAULT 0;

UPDATE permissions p
SET module_code = v.module_code, action = v.action, scope = v.scope, sort_order = v.sort_order
FROM (VALUES
    -- Platform
    ('PLATFORM_SOCIETY_CREATE',   'PLATFORM_SOCIETIES', 'CREATE',  'PLATFORM',      1),
    ('PLATFORM_SOCIETY_STATUS',   'PLATFORM_SOCIETIES', 'MANAGE',  'PLATFORM',      2),
    ('PLATFORM_ADMIN_MANAGE',     'PLATFORM_ADMINS',    'MANAGE',  'PLATFORM',      3),
    ('PLATFORM_USER_STATUS',      'PLATFORM_USERS',     'EDIT',    'PLATFORM',      4),
    ('PLATFORM_ROLE_MANAGE',      'PLATFORM_ROLES',     'MANAGE',  'PLATFORM',      5),
    ('PLATFORM_STATS_VIEW',       'PLATFORM_REPORTS',   'VIEW',    'PLATFORM',      6),
    ('PLATFORM_SETTINGS_MANAGE',  'PLATFORM_SETTINGS',  'MANAGE',  'PLATFORM',      7),
    -- Society administration
    ('SOCIETY_VIEW',              'SOCIETY_DETAILS',    'VIEW',    'SOCIETY',      10),
    ('SOCIETY_UPDATE',            'SOCIETY_DETAILS',    'EDIT',    'SOCIETY',      11),
    ('STRUCTURE_MANAGE',          'TOWERS_FLATS',       'MANAGE',  'SOCIETY',      12),
    ('PARKING_VIEW',              'PARKING',            'VIEW',    'SOCIETY',      13),
    ('PARKING_INVENTORY_MANAGE',  'PARKING',            'EDIT',    'SOCIETY',      14),
    ('PARKING_ALLOCATION_MANAGE', 'PARKING',            'ASSIGN',  'SOCIETY',      15),
    ('PARKING_SETTINGS_MANAGE',   'PARKING',            'MANAGE',  'SOCIETY',      16),
    ('ROLE_VIEW',                 'ROLES',              'VIEW',    'SOCIETY',      20),
    ('ROLE_ASSIGN',               'ROLES',              'ASSIGN',  'SOCIETY',      21),
    ('ROLE_MANAGE',               'ROLES',              'MANAGE',  'SOCIETY',      22),
    ('RESIDENT_VIEW',             'RESIDENTS',          'VIEW',    'SOCIETY',      23),
    ('RESIDENT_MANAGE',           'RESIDENTS',          'MANAGE',  'SOCIETY',      24),
    ('STAFF_VIEW',                'DOMESTIC_HELP',      'VIEW',    'SOCIETY',      25),
    ('STAFF_MANAGE',              'DOMESTIC_HELP',      'MANAGE',  'SOCIETY',      26),
    ('VISITOR_LOG_VIEW',          'VISITORS',           'VIEW',    'SOCIETY',      30),
    ('DELIVERY_LOG_VIEW',         'DELIVERIES',         'VIEW',    'SOCIETY',      31),
    ('PARKING_LOG_VIEW',          'VEHICLE_ENTRY',      'VIEW',    'SOCIETY',      32),
    ('VEHICLE_MANAGE',            'VEHICLES',           'MANAGE',  'SOCIETY',      33),
    ('GATE_MANAGE',               'GATES',              'MANAGE',  'SOCIETY',      40),
    ('GUARD_MANAGE',              'SECURITY_GUARDS',    'MANAGE',  'SOCIETY',      41),
    ('EMERGENCY_RESPOND',         'EMERGENCY_ALERTS',   'MANAGE',  'SOCIETY',      42),
    ('BILLING_MANAGE',            'MAINTENANCE_BILLS',  'MANAGE',  'SOCIETY',      50),
    ('PARKING_PAYMENT_MANAGE',    'PARKING_PAYMENTS',   'APPROVE', 'SOCIETY',      51),
    ('PARKING_RATE_MANAGE',       'PARKING_PAYMENTS',   'MANAGE',  'SOCIETY',      52),
    ('COMPLAINT_MANAGE',          'COMPLAINTS',         'MANAGE',  'SOCIETY',      60),
    ('AMENITY_MANAGE',            'AMENITIES',          'MANAGE',  'SOCIETY',      70),
    ('NOTICE_READ',               'NOTICES',            'VIEW',    'SOCIETY',      80),
    ('NOTICE_MANAGE',             'NOTICES',            'MANAGE',  'SOCIETY',      81),
    ('REPORT_VIEW',               'SOCIETY_REPORTS',    'VIEW',    'SOCIETY',      90),
    ('PARKING_REPORT_VIEW',       'PARKING_REPORTS',    'VIEW',    'SOCIETY',      91),
    ('AUDIT_VIEW',                'AUDIT_LOGS',         'VIEW',    'SOCIETY',      92),
    -- Resident app (own flat only)
    ('FLAT_VIEW_OWN',             'RESIDENT_APP',       'USE',     'RESIDENT_APP', 100),
    ('RESIDENT_REQUEST',          'RESIDENT_APP',       'USE',     'RESIDENT_APP', 101),
    ('FAMILY_MANAGE',             'RESIDENT_APP',       'USE',     'RESIDENT_APP', 102),
    ('VISITOR_INVITE',            'RESIDENT_APP',       'USE',     'RESIDENT_APP', 103),
    ('VISITOR_DECIDE',            'RESIDENT_APP',       'USE',     'RESIDENT_APP', 104),
    ('VISITOR_VIEW_OWN',          'RESIDENT_APP',       'USE',     'RESIDENT_APP', 105),
    ('DELIVERY_DECIDE',           'RESIDENT_APP',       'USE',     'RESIDENT_APP', 106),
    ('DELIVERY_VIEW_OWN',         'RESIDENT_APP',       'USE',     'RESIDENT_APP', 107),
    ('STAFF_VIEW_OWN',            'RESIDENT_APP',       'USE',     'RESIDENT_APP', 108),
    ('COMPLAINT_CREATE',          'RESIDENT_APP',       'USE',     'RESIDENT_APP', 109),
    ('COMPLAINT_VIEW_OWN',        'RESIDENT_APP',       'USE',     'RESIDENT_APP', 110),
    ('VEHICLE_REGISTER_OWN',      'RESIDENT_APP',       'USE',     'RESIDENT_APP', 111),
    ('PARKING_REQUEST',           'RESIDENT_APP',       'USE',     'RESIDENT_APP', 112),
    ('PARKING_VIEW_OWN',          'RESIDENT_APP',       'USE',     'RESIDENT_APP', 113),
    ('COMMUNITY_PARTICIPATE',     'RESIDENT_APP',       'USE',     'RESIDENT_APP', 114),
    ('GATE_PASS_CREATE',          'RESIDENT_APP',       'USE',     'RESIDENT_APP', 115),
    ('KID_PASS_CREATE',           'RESIDENT_APP',       'USE',     'RESIDENT_APP', 116),
    ('EMERGENCY_RAISE',           'RESIDENT_APP',       'USE',     'RESIDENT_APP', 117),
    ('AMENITY_BOOK',              'RESIDENT_APP',       'USE',     'RESIDENT_APP', 118),
    ('BILL_VIEW_OWN',             'RESIDENT_APP',       'USE',     'RESIDENT_APP', 119),
    -- Guard app (on duty at an assigned gate)
    ('GATE_VISITOR_OPERATE',      'GUARD_APP',          'USE',     'GUARD_APP',    200),
    ('GATE_DELIVERY_OPERATE',     'GUARD_APP',          'USE',     'GUARD_APP',    201),
    ('GATE_STAFF_OPERATE',        'GUARD_APP',          'USE',     'GUARD_APP',    202),
    ('GATE_VEHICLE_OPERATE',      'GUARD_APP',          'USE',     'GUARD_APP',    203),
    ('GATE_LOG_VIEW',             'GUARD_APP',          'USE',     'GUARD_APP',    204)
) AS v (code, module_code, action, scope, sort_order)
WHERE p.code = v.code;

-- Fails the migration if any permission was left without a place in the catalog.
ALTER TABLE permissions
    ALTER COLUMN module_code SET NOT NULL,
    ALTER COLUMN action SET NOT NULL,
    ALTER COLUMN scope SET NOT NULL,
    ADD CONSTRAINT ck_permissions_action
        CHECK (action IN ('VIEW', 'CREATE', 'EDIT', 'DELETE', 'APPROVE', 'EXPORT', 'ASSIGN', 'MANAGE', 'USE')),
    ADD CONSTRAINT ck_permissions_scope CHECK (scope IN ('PLATFORM', 'SOCIETY', 'RESIDENT_APP', 'GUARD_APP')),
    ADD CONSTRAINT ck_permissions_app_action CHECK ((scope IN ('RESIDENT_APP', 'GUARD_APP')) = (action = 'USE'));

-- One permission per matrix cell.
CREATE UNIQUE INDEX uq_permissions_matrix_cell ON permissions (module_code, action) WHERE scope IN ('PLATFORM', 'SOCIETY');

-- ---------------------------------------------------------------------------------------------------------- roles

ALTER TABLE roles
    ADD COLUMN name       varchar(80),
    ADD COLUMN category   varchar(30),
    ADD COLUMN base_type  varchar(20),
    ADD COLUMN society_id uuid REFERENCES societies (id),
    ADD COLUMN is_system  boolean     NOT NULL DEFAULT false,
    ADD COLUMN status     varchar(20) NOT NULL DEFAULT 'ACTIVE',
    ADD COLUMN sort_order integer     NOT NULL DEFAULT 1000,
    ADD COLUMN created_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN created_by uuid REFERENCES users (id),
    ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN updated_by uuid REFERENCES users (id),
    ADD COLUMN version    bigint      NOT NULL DEFAULT 0;

UPDATE roles r
SET name = v.name, category = v.category, base_type = v.base_type, sort_order = v.sort_order, is_system = true
FROM (VALUES
    ('SUPER_ADMIN',   'Super Admin',               'PLATFORM',       'PLATFORM',  1),
    ('SOCIETY_ADMIN', 'Society Admin',             'ADMINISTRATION', 'ADMIN',    10),
    ('GUARD',         'Security Guard',            'SECURITY',       'GUARD',   200),
    ('RESIDENT',      'Resident (Owner / Tenant)', 'RESIDENT',       'RESIDENT', 300)
) AS v (code, name, category, base_type, sort_order)
WHERE r.code = v.code;

INSERT INTO roles (code, description, scope, name, category, base_type, sort_order) VALUES
    ('COMMUNITY_ADMIN',  'Runs community communication, amenities and resident issues',  'SOCIETY', 'Community Admin',        'ADMINISTRATION', 'ADMIN', 20),
    ('SOCIETY_MANAGER',  'Day-to-day operations of the society office',                   'SOCIETY', 'Society Manager',        'OPERATIONS',     'ADMIN', 30),
    ('PRESIDENT',        'Committee president / chairman: oversight and approvals',       'SOCIETY', 'President / Chairman',   'COMMITTEE',      'ADMIN', 40),
    ('SECRETARY',        'Committee secretary: residents, notices and records',           'SOCIETY', 'Secretary',              'COMMITTEE',      'ADMIN', 50),
    ('TREASURER',        'Finance and accounting management, including approvals',        'SOCIETY', 'Treasurer',              'FINANCE',        'ADMIN', 60),
    ('ACCOUNTANT',       'Accounting operations: bills and payments',                     'SOCIETY', 'Accountant',             'FINANCE',        'ADMIN', 70),
    ('AUDITOR',          'Read-only access to financial data, reports and the audit log', 'SOCIETY', 'Auditor',                'FINANCE',        'ADMIN', 80),
    ('SECURITY_ADMIN',   'Configures society security: gates, guards, staff and vehicles', 'SOCIETY', 'Society Security Admin', 'SECURITY',       'ADMIN', 90),
    ('SECURITY_MANAGER', 'Supervises guards, visitor and gate activity',                  'SOCIETY', 'Security Manager',       'SECURITY',       'ADMIN', 100),
    ('HELPDESK_MANAGER', 'Handles complaints and the helpdesk',                           'SOCIETY', 'Helpdesk Manager',       'OPERATIONS',     'ADMIN', 110),
    ('FACILITY_MANAGER', 'Amenities, facility maintenance and parking inventory',         'SOCIETY', 'Facility Manager',       'OPERATIONS',     'ADMIN', 120),
    ('UTILITY_MANAGER',  'Utilities: outage notices and utility complaints',              'SOCIETY', 'Utility Manager',        'OPERATIONS',     'ADMIN', 130),
    ('READ_ONLY_ADMIN',  'Read-only access to the society administration',                'SOCIETY', 'Read-Only Admin',        'ADMINISTRATION', 'ADMIN', 140);

-- All roles so far are predefined templates: they cannot be deleted (their permissions stay configurable).
UPDATE roles SET is_system = true;

ALTER TABLE roles
    ALTER COLUMN name SET NOT NULL,
    ALTER COLUMN category SET NOT NULL,
    ALTER COLUMN base_type SET NOT NULL,
    ADD CONSTRAINT ck_roles_base_type CHECK (base_type IN ('PLATFORM', 'ADMIN', 'GUARD', 'RESIDENT')),
    ADD CONSTRAINT ck_roles_status CHECK (status IN ('ACTIVE', 'INACTIVE')),
    ADD CONSTRAINT ck_roles_category
        CHECK (category IN ('PLATFORM', 'ADMINISTRATION', 'COMMITTEE', 'FINANCE', 'SECURITY', 'OPERATIONS', 'RESIDENT', 'CUSTOM')),
    ADD CONSTRAINT ck_roles_scope_matches_type CHECK ((scope = 'PLATFORM') = (base_type = 'PLATFORM')),
    -- Custom (society) roles are always administrative and never system roles.
    ADD CONSTRAINT ck_roles_custom CHECK (society_id IS NULL OR (base_type = 'ADMIN' AND NOT is_system));

CREATE UNIQUE INDEX uq_roles_template_name ON roles (lower(name)) WHERE society_id IS NULL;
CREATE UNIQUE INDEX uq_roles_society_name ON roles (society_id, lower(name)) WHERE society_id IS NOT NULL;

ALTER TABLE role_permissions
    ADD COLUMN granted_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN granted_by uuid REFERENCES users (id);

ALTER TABLE society_memberships
    ADD COLUMN assigned_by uuid REFERENCES users (id);

-- ------------------------------------------------------------------------------------------------ database guards

CREATE OR REPLACE FUNCTION check_role_permission_scope() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    role_type  varchar(20);
    perm_scope varchar(20);
BEGIN
    SELECT base_type INTO role_type FROM roles WHERE code = NEW.role_code;
    SELECT scope INTO perm_scope FROM permissions WHERE code = NEW.permission_code;
    IF (perm_scope = 'PLATFORM' AND role_type <> 'PLATFORM')
        OR (perm_scope = 'RESIDENT_APP' AND role_type <> 'RESIDENT')
        OR (perm_scope = 'GUARD_APP' AND role_type <> 'GUARD') THEN
        RAISE EXCEPTION 'Permission % (scope %) cannot be granted to role % (type %)',
            NEW.permission_code, perm_scope, NEW.role_code, role_type USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_role_permissions_scope BEFORE INSERT OR UPDATE ON role_permissions
    FOR EACH ROW EXECUTE FUNCTION check_role_permission_scope();

CREATE OR REPLACE FUNCTION check_membership_role() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    r_scope   varchar(20);
    r_society uuid;
BEGIN
    SELECT scope, society_id INTO r_scope, r_society FROM roles WHERE code = NEW.role_code;
    IF r_scope <> 'SOCIETY' OR (r_society IS NOT NULL AND r_society <> NEW.society_id) THEN
        RAISE EXCEPTION 'Role % cannot be held in society %', NEW.role_code, NEW.society_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_society_memberships_role BEFORE INSERT OR UPDATE OF role_code, society_id ON society_memberships
    FOR EACH ROW EXECUTE FUNCTION check_membership_role();

-- ------------------------------------------------------------------------------------------- default grants

-- Role management for the platform and society administrators.
INSERT INTO role_permissions (role_code, permission_code) VALUES
    ('SUPER_ADMIN',   'PLATFORM_ROLE_MANAGE'),
    ('SUPER_ADMIN',   'ROLE_VIEW'),
    ('SUPER_ADMIN',   'ROLE_MANAGE'),
    ('SUPER_ADMIN',   'ROLE_ASSIGN'),
    ('SOCIETY_ADMIN', 'ROLE_VIEW'),
    ('SOCIETY_ADMIN', 'ROLE_MANAGE'),
    ('SOCIETY_ADMIN', 'ROLE_ASSIGN');

-- Templates for the new administrative roles. Configurable afterwards; these are only the starting point.
INSERT INTO role_permissions (role_code, permission_code)
SELECT t.role_code, unnest(t.permissions)
FROM (VALUES
    ('COMMUNITY_ADMIN', ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'NOTICE_READ', 'NOTICE_MANAGE', 'COMPLAINT_MANAGE',
                              'AMENITY_MANAGE', 'REPORT_VIEW']),
    ('SOCIETY_MANAGER', ARRAY['SOCIETY_VIEW', 'STRUCTURE_MANAGE', 'RESIDENT_VIEW', 'RESIDENT_MANAGE', 'GUARD_MANAGE',
                              'GATE_MANAGE', 'VISITOR_LOG_VIEW', 'DELIVERY_LOG_VIEW', 'STAFF_VIEW', 'STAFF_MANAGE',
                              'COMPLAINT_MANAGE', 'NOTICE_READ', 'NOTICE_MANAGE', 'AMENITY_MANAGE', 'REPORT_VIEW',
                              'PARKING_VIEW', 'PARKING_INVENTORY_MANAGE', 'PARKING_ALLOCATION_MANAGE', 'VEHICLE_MANAGE',
                              'PARKING_LOG_VIEW']),
    ('PRESIDENT',       ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'RESIDENT_MANAGE', 'VISITOR_LOG_VIEW', 'DELIVERY_LOG_VIEW',
                              'STAFF_VIEW', 'COMPLAINT_MANAGE', 'NOTICE_READ', 'NOTICE_MANAGE', 'PARKING_VIEW',
                              'PARKING_LOG_VIEW', 'PARKING_REPORT_VIEW', 'REPORT_VIEW', 'AUDIT_VIEW', 'ROLE_VIEW']),
    ('SECRETARY',       ARRAY['SOCIETY_VIEW', 'SOCIETY_UPDATE', 'RESIDENT_VIEW', 'RESIDENT_MANAGE', 'VISITOR_LOG_VIEW',
                              'DELIVERY_LOG_VIEW', 'STAFF_VIEW', 'COMPLAINT_MANAGE', 'NOTICE_READ', 'NOTICE_MANAGE',
                              'AMENITY_MANAGE', 'REPORT_VIEW', 'AUDIT_VIEW', 'ROLE_VIEW']),
    ('TREASURER',       ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'BILLING_MANAGE', 'PARKING_VIEW', 'PARKING_RATE_MANAGE',
                              'PARKING_PAYMENT_MANAGE', 'PARKING_LOG_VIEW', 'PARKING_REPORT_VIEW', 'NOTICE_READ',
                              'REPORT_VIEW', 'AUDIT_VIEW']),
    ('ACCOUNTANT',      ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'BILLING_MANAGE', 'PARKING_VIEW', 'PARKING_LOG_VIEW',
                              'PARKING_REPORT_VIEW', 'NOTICE_READ', 'REPORT_VIEW']),
    ('AUDITOR',         ARRAY['SOCIETY_VIEW', 'PARKING_VIEW', 'PARKING_LOG_VIEW', 'PARKING_REPORT_VIEW', 'NOTICE_READ',
                              'REPORT_VIEW', 'AUDIT_VIEW', 'ROLE_VIEW']),
    ('SECURITY_ADMIN',  ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'GUARD_MANAGE', 'GATE_MANAGE', 'VISITOR_LOG_VIEW',
                              'DELIVERY_LOG_VIEW', 'STAFF_VIEW', 'STAFF_MANAGE', 'VEHICLE_MANAGE', 'PARKING_VIEW',
                              'PARKING_LOG_VIEW', 'EMERGENCY_RESPOND', 'NOTICE_READ', 'REPORT_VIEW', 'AUDIT_VIEW']),
    ('SECURITY_MANAGER', ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'GUARD_MANAGE', 'VISITOR_LOG_VIEW', 'DELIVERY_LOG_VIEW',
                               'STAFF_VIEW', 'PARKING_VIEW', 'PARKING_LOG_VIEW', 'EMERGENCY_RESPOND', 'NOTICE_READ',
                               'REPORT_VIEW']),
    ('HELPDESK_MANAGER', ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'COMPLAINT_MANAGE', 'NOTICE_READ', 'REPORT_VIEW']),
    ('FACILITY_MANAGER', ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'STAFF_VIEW', 'AMENITY_MANAGE', 'COMPLAINT_MANAGE',
                               'PARKING_VIEW', 'PARKING_INVENTORY_MANAGE', 'NOTICE_READ', 'REPORT_VIEW']),
    ('UTILITY_MANAGER',  ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'COMPLAINT_MANAGE', 'NOTICE_READ', 'NOTICE_MANAGE',
                               'REPORT_VIEW']),
    ('READ_ONLY_ADMIN',  ARRAY['SOCIETY_VIEW', 'RESIDENT_VIEW', 'VISITOR_LOG_VIEW', 'DELIVERY_LOG_VIEW', 'STAFF_VIEW',
                               'PARKING_VIEW', 'PARKING_LOG_VIEW', 'PARKING_REPORT_VIEW', 'NOTICE_READ', 'REPORT_VIEW',
                               'AUDIT_VIEW', 'ROLE_VIEW'])
) AS t (role_code, permissions);
