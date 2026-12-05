-- V15: fine-grained permissions (configurable roles, phase 3).
--
-- Coarse "manage everything" codes become one permission per operation, so a role can, for example, see bills without
-- issuing them, record payments without waiving them, or answer complaints without assigning them. Each new code
-- guards real API operations (see docs/api-contracts.md, "Permissions").
--
--   RESIDENT_MANAGE  -> RESIDENT_CREATE, RESIDENT_EDIT, RESIDENT_DELETE, RESIDENT_APPROVE
--   STAFF_MANAGE     -> STAFF_CREATE, STAFF_EDIT
--   VEHICLE_MANAGE   -> VEHICLE_VIEW, VEHICLE_CREATE, VEHICLE_EDIT, VEHICLE_APPROVE
--   GUARD_MANAGE     -> GUARD_VIEW, GUARD_CREATE, GUARD_EDIT, GUARD_ASSIGN
--   BILLING_MANAGE   -> BILL_VIEW, BILL_CREATE, BILL_PAYMENT_RECORD, BILL_WAIVE
--   COMPLAINT_MANAGE -> COMPLAINT_VIEW, COMPLAINT_EDIT, COMPLAINT_ASSIGN
--   NOTICE_MANAGE    -> NOTICE_CREATE, NOTICE_EDIT, NOTICE_DELETE, NOTICE_PUBLISH
--   AMENITY_MANAGE         stays (amenity set-up) + AMENITY_VIEW, AMENITY_APPROVE (bookings)
--   PARKING_PAYMENT_MANAGE stays (refunds and waivers) + PARKING_PAYMENT_RECORD (record / confirm payments)
--   REPORT_VIEW            stays + REPORT_EXPORT (CSV downloads in the dashboard)
--
-- No role loses access: every role holding an old code gets all of its replacements. Then the templates are brought in
-- line with the role descriptions: the Accountant records payments but no longer waives bills (financial approvals stay
-- with the Treasurer and the Society Admin), and the read-only templates can see the modules they could not see before.

-- ------------------------------------------------------------------------------------------------ new permissions

INSERT INTO permissions (code, description, module_code, action, scope) VALUES
    ('RESIDENT_CREATE',        'Add residents to flats',                                          'RESIDENTS',         'CREATE',  'SOCIETY'),
    ('RESIDENT_EDIT',          'Edit residents and move them to another flat',                    'RESIDENTS',         'EDIT',    'SOCIETY'),
    ('RESIDENT_DELETE',        'End a residency when a resident moves out',                       'RESIDENTS',         'DELETE',  'SOCIETY'),
    ('RESIDENT_APPROVE',       'Approve or reject requests to join a flat',                       'RESIDENTS',         'APPROVE', 'SOCIETY'),
    ('STAFF_CREATE',           'Register domestic help',                                          'DOMESTIC_HELP',     'CREATE',  'SOCIETY'),
    ('STAFF_EDIT',             'Edit domestic help: details, photo, flats and status',            'DOMESTIC_HELP',     'EDIT',    'SOCIETY'),
    ('VEHICLE_VIEW',           'View all vehicles registered in the society',                     'VEHICLES',          'VIEW',    'SOCIETY'),
    ('VEHICLE_CREATE',         'Register vehicles for flats and for the society',                 'VEHICLES',          'CREATE',  'SOCIETY'),
    ('VEHICLE_EDIT',           'Edit vehicles and switch them on or off',                         'VEHICLES',          'EDIT',    'SOCIETY'),
    ('VEHICLE_APPROVE',        'Approve, reject and suspend vehicle registrations',               'VEHICLES',          'APPROVE', 'SOCIETY'),
    ('GUARD_VIEW',             'View security guards, their gates and their activity',            'SECURITY_GUARDS',   'VIEW',    'SOCIETY'),
    ('GUARD_CREATE',           'Register security guards',                                        'SECURITY_GUARDS',   'CREATE',  'SOCIETY'),
    ('GUARD_EDIT',             'Edit guards, their gate permissions and their status',            'SECURITY_GUARDS',   'EDIT',    'SOCIETY'),
    ('GUARD_ASSIGN',           'Assign guards to gates and shifts',                               'SECURITY_GUARDS',   'ASSIGN',  'SOCIETY'),
    ('BILL_VIEW',              'View every flat''s maintenance bills and payments',               'MAINTENANCE_BILLS', 'VIEW',    'SOCIETY'),
    ('BILL_CREATE',            'Issue maintenance bills',                                         'MAINTENANCE_BILLS', 'CREATE',  'SOCIETY'),
    ('BILL_PAYMENT_RECORD',    'Record payments received against maintenance bills',              'MAINTENANCE_BILLS', 'EDIT',    'SOCIETY'),
    ('BILL_WAIVE',             'Waive maintenance bills (approve writing off what is due)',       'MAINTENANCE_BILLS', 'APPROVE', 'SOCIETY'),
    ('PARKING_PAYMENT_RECORD', 'Record and confirm parking payments received by the office',      'PARKING_PAYMENTS',  'CREATE',  'SOCIETY'),
    ('COMPLAINT_VIEW',         'View all complaints of the society, including internal notes',   'COMPLAINTS',        'VIEW',    'SOCIETY'),
    ('COMPLAINT_EDIT',         'Reply to complaints, add internal notes and change their status', 'COMPLAINTS',        'EDIT',    'SOCIETY'),
    ('COMPLAINT_ASSIGN',       'Assign complaints to staff',                                      'COMPLAINTS',        'ASSIGN',  'SOCIETY'),
    ('AMENITY_VIEW',           'View every flat''s amenity bookings',                             'AMENITIES',         'VIEW',    'SOCIETY'),
    ('AMENITY_APPROVE',        'Confirm or reject pending amenity bookings',                      'AMENITIES',         'APPROVE', 'SOCIETY'),
    ('NOTICE_CREATE',          'Draft new notices',                                               'NOTICES',           'CREATE',  'SOCIETY'),
    ('NOTICE_EDIT',            'Edit notices and their attachments',                              'NOTICES',           'EDIT',    'SOCIETY'),
    ('NOTICE_DELETE',          'Delete notices',                                                  'NOTICES',           'DELETE',  'SOCIETY'),
    ('NOTICE_PUBLISH',         'Publish notices to residents and guards',                         'NOTICES',           'APPROVE', 'SOCIETY'),
    ('REPORT_EXPORT',          'Download lists and reports as CSV files',                         'SOCIETY_REPORTS',   'EXPORT',  'SOCIETY');

-- The codes that stay keep their matrix cell; their wording now matches what is left in them.
UPDATE permissions SET description = 'Add and change amenities, their slots and booking rules' WHERE code = 'AMENITY_MANAGE';
UPDATE permissions SET description = 'Refund parking payments and waive parking charges' WHERE code = 'PARKING_PAYMENT_MANAGE';
UPDATE permissions SET description = 'View residents and requests to join a flat' WHERE code = 'RESIDENT_VIEW';
UPDATE permissions SET description = 'Read the society''s published notices' WHERE code = 'NOTICE_READ';

-- ------------------------------------------------------------------------- no role loses access

INSERT INTO role_permissions (role_code, permission_code)
SELECT DISTINCT rp.role_code, m.new_code
FROM role_permissions rp
JOIN (VALUES
    ('RESIDENT_MANAGE',        'RESIDENT_CREATE'),
    ('RESIDENT_MANAGE',        'RESIDENT_EDIT'),
    ('RESIDENT_MANAGE',        'RESIDENT_DELETE'),
    ('RESIDENT_MANAGE',        'RESIDENT_APPROVE'),
    ('STAFF_MANAGE',           'STAFF_CREATE'),
    ('STAFF_MANAGE',           'STAFF_EDIT'),
    ('VEHICLE_MANAGE',         'VEHICLE_VIEW'),
    ('VEHICLE_MANAGE',         'VEHICLE_CREATE'),
    ('VEHICLE_MANAGE',         'VEHICLE_EDIT'),
    ('VEHICLE_MANAGE',         'VEHICLE_APPROVE'),
    ('GUARD_MANAGE',           'GUARD_VIEW'),
    ('GUARD_MANAGE',           'GUARD_CREATE'),
    ('GUARD_MANAGE',           'GUARD_EDIT'),
    ('GUARD_MANAGE',           'GUARD_ASSIGN'),
    ('BILLING_MANAGE',         'BILL_VIEW'),
    ('BILLING_MANAGE',         'BILL_CREATE'),
    ('BILLING_MANAGE',         'BILL_PAYMENT_RECORD'),
    ('BILLING_MANAGE',         'BILL_WAIVE'),
    ('COMPLAINT_MANAGE',       'COMPLAINT_VIEW'),
    ('COMPLAINT_MANAGE',       'COMPLAINT_EDIT'),
    ('COMPLAINT_MANAGE',       'COMPLAINT_ASSIGN'),
    ('NOTICE_MANAGE',          'NOTICE_CREATE'),
    ('NOTICE_MANAGE',          'NOTICE_EDIT'),
    ('NOTICE_MANAGE',          'NOTICE_DELETE'),
    ('NOTICE_MANAGE',          'NOTICE_PUBLISH'),
    ('AMENITY_MANAGE',         'AMENITY_VIEW'),
    ('AMENITY_MANAGE',         'AMENITY_APPROVE'),
    ('PARKING_PAYMENT_MANAGE', 'PARKING_PAYMENT_RECORD')
) AS m (old_code, new_code) ON m.old_code = rp.permission_code
ON CONFLICT DO NOTHING;

-- Export buttons used to show to everyone who could open a page; staff roles that see reports keep downloading.
-- The Read-Only Admin template only looks.
INSERT INTO role_permissions (role_code, permission_code)
SELECT rp.role_code, 'REPORT_EXPORT'
FROM role_permissions rp
JOIN roles r ON r.code = rp.role_code
WHERE rp.permission_code = 'REPORT_VIEW' AND r.base_type IN ('PLATFORM', 'ADMIN') AND r.code <> 'READ_ONLY_ADMIN'
ON CONFLICT DO NOTHING;

-- ---------------------------------------------------------------------------------------- templates

-- Accountant: accounting operations. Records bill and parking payments; waivers and refunds are approvals.
DELETE FROM role_permissions WHERE role_code = 'ACCOUNTANT' AND permission_code = 'BILL_WAIVE';
INSERT INTO role_permissions (role_code, permission_code) VALUES
    ('ACCOUNTANT',      'PARKING_PAYMENT_RECORD'),
    -- Auditor: read-only financial data.
    ('AUDITOR',         'BILL_VIEW'),
    -- Read-Only Admin: sees every module of the society administration, changes nothing.
    ('READ_ONLY_ADMIN', 'VEHICLE_VIEW'),
    ('READ_ONLY_ADMIN', 'GUARD_VIEW'),
    ('READ_ONLY_ADMIN', 'BILL_VIEW'),
    ('READ_ONLY_ADMIN', 'COMPLAINT_VIEW'),
    ('READ_ONLY_ADMIN', 'AMENITY_VIEW')
ON CONFLICT DO NOTHING;

-- Society Admins and the platform hold every society permission, so they can hand out every staff template.
INSERT INTO role_permissions (role_code, permission_code)
SELECT r.code, p.code
FROM roles r CROSS JOIN permissions p
WHERE r.code IN ('SUPER_ADMIN', 'SOCIETY_ADMIN') AND p.scope = 'SOCIETY'
ON CONFLICT DO NOTHING;

-- Open role editors must reload before saving (optimistic locking on roles.version).
UPDATE roles SET version = version + 1, updated_at = now()
WHERE code IN (SELECT role_code FROM role_permissions
               WHERE permission_code IN ('RESIDENT_CREATE', 'STAFF_CREATE', 'VEHICLE_VIEW', 'GUARD_VIEW', 'BILL_VIEW',
                                         'PARKING_PAYMENT_RECORD', 'COMPLAINT_VIEW', 'AMENITY_VIEW', 'NOTICE_CREATE',
                                         'REPORT_EXPORT'));

-- ------------------------------------------------------------------------------------------- old codes

-- role_permissions rows go with them (ON DELETE CASCADE).
DELETE FROM permissions
WHERE code IN ('RESIDENT_MANAGE', 'STAFF_MANAGE', 'VEHICLE_MANAGE', 'GUARD_MANAGE', 'BILLING_MANAGE', 'COMPLAINT_MANAGE',
               'NOTICE_MANAGE');

-- ------------------------------------------------------------------------------------------- matrix order

-- Society permissions in module order, actions in matrix column order (View, Create, Edit, Delete, Approve, Export,
-- Assign, Manage).
UPDATE permissions p
SET sort_order = v.sort_order
FROM (VALUES
    ('SOCIETY_VIEW',              10),
    ('SOCIETY_UPDATE',            11),
    ('STRUCTURE_MANAGE',          12),
    ('PARKING_VIEW',              13),
    ('PARKING_INVENTORY_MANAGE',  14),
    ('PARKING_ALLOCATION_MANAGE', 15),
    ('PARKING_SETTINGS_MANAGE',   16),
    ('ROLE_VIEW',                 17),
    ('ROLE_ASSIGN',               18),
    ('ROLE_MANAGE',               19),
    ('RESIDENT_VIEW',             20),
    ('RESIDENT_CREATE',           21),
    ('RESIDENT_EDIT',             22),
    ('RESIDENT_DELETE',           23),
    ('RESIDENT_APPROVE',          24),
    ('STAFF_VIEW',                25),
    ('STAFF_CREATE',              26),
    ('STAFF_EDIT',                27),
    ('VISITOR_LOG_VIEW',          28),
    ('DELIVERY_LOG_VIEW',         29),
    ('PARKING_LOG_VIEW',          30),
    ('VEHICLE_VIEW',              31),
    ('VEHICLE_CREATE',            32),
    ('VEHICLE_EDIT',              33),
    ('VEHICLE_APPROVE',           34),
    ('GATE_MANAGE',               35),
    ('GUARD_VIEW',                36),
    ('GUARD_CREATE',              37),
    ('GUARD_EDIT',                38),
    ('GUARD_ASSIGN',              39),
    ('BILL_VIEW',                 40),
    ('BILL_CREATE',               41),
    ('BILL_PAYMENT_RECORD',       42),
    ('BILL_WAIVE',                43),
    ('PARKING_PAYMENT_RECORD',    44),
    ('PARKING_PAYMENT_MANAGE',    45),
    ('PARKING_RATE_MANAGE',       46),
    ('COMPLAINT_VIEW',            47),
    ('COMPLAINT_EDIT',            48),
    ('COMPLAINT_ASSIGN',          49),
    ('AMENITY_VIEW',              50),
    ('AMENITY_APPROVE',           51),
    ('AMENITY_MANAGE',            52),
    ('NOTICE_READ',               53),
    ('NOTICE_CREATE',             54),
    ('NOTICE_EDIT',               55),
    ('NOTICE_DELETE',             56),
    ('NOTICE_PUBLISH',            57),
    ('REPORT_VIEW',               58),
    ('REPORT_EXPORT',             59),
    ('PARKING_REPORT_VIEW',       60),
    ('AUDIT_VIEW',                61)
) AS v (code, sort_order)
WHERE p.code = v.code;
