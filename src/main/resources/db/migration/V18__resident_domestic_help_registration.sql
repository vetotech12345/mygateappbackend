-- V18: residents register their own domestic help; the society office approves.
--
-- A resident adds a maid, cook, driver, cleaner, babysitter, caretaker or other help to their flat in the app:
--   * someone the society does not know yet (no domestic_staff row with that mobile) is saved as a PENDING
--     registration. It stays INACTIVE, so the gate cannot check them in, until the office approves it
--     (STAFF_APPROVE; activating it on the existing staff page counts as approval). A rejection keeps the reason; a
--     resident of the flat can correct and resubmit it. Removing the person from every flat while the registration
--     is still open withdraws it (CANCELLED).
--   * someone the society already approved is linked to the flat at once: one person is one row per society
--     (uq_staff_mobile), never a duplicate. Residents cannot add people the office deactivated.
-- Staff the office registers are APPROVED, as before (existing rows too).

-- --------------------------------------------------------------------------------------------- categories

ALTER TABLE domestic_staff DROP CONSTRAINT domestic_staff_category_check;
ALTER TABLE domestic_staff ADD CONSTRAINT ck_staff_category
    CHECK (category IN ('MAID', 'COOK', 'DRIVER', 'CLEANER', 'BABYSITTER', 'CARETAKER', 'OTHER'));

-- ----------------------------------------------------------------------------------------- registration

ALTER TABLE domestic_staff
    ADD COLUMN approval_status    varchar(20)  NOT NULL DEFAULT 'APPROVED',
    -- The flat a resident registered them for, and who (NULL: registered by the office).
    ADD COLUMN registered_flat_id uuid,
    ADD COLUMN registered_by      uuid         REFERENCES users (id),
    ADD COLUMN submitted_at       timestamptz,
    -- The office's decision on a resident's registration; decision_note is the reason of a rejection.
    ADD COLUMN decided_by         uuid         REFERENCES users (id),
    ADD COLUMN decided_at         timestamptz,
    ADD COLUMN decision_note      varchar(200);

ALTER TABLE domestic_staff
    ADD CONSTRAINT ck_staff_approval_status CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    ADD CONSTRAINT fk_staff_registered_flat FOREIGN KEY (registered_flat_id, society_id) REFERENCES flats (id, society_id),
    -- Only people the society approved can be active at the gate.
    ADD CONSTRAINT ck_staff_active_needs_approval CHECK (status = 'INACTIVE' OR approval_status = 'APPROVED'),
    ADD CONSTRAINT ck_staff_rejection_reason CHECK (approval_status <> 'REJECTED' OR decision_note IS NOT NULL),
    -- Anything but APPROVED comes from a resident's registration.
    ADD CONSTRAINT ck_staff_registration CHECK (approval_status = 'APPROVED'
        OR (registered_flat_id IS NOT NULL AND submitted_at IS NOT NULL));

-- The office's approval queue.
CREATE INDEX ix_staff_pending ON domestic_staff (society_id, submitted_at) WHERE approval_status = 'PENDING';
CREATE INDEX ix_staff_registered_flat ON domestic_staff (registered_flat_id) WHERE registered_flat_id IS NOT NULL;

-- Who linked a person to a flat or ended the link (office or resident); limits how many people a resident adds a day.
ALTER TABLE domestic_staff_flat_assignments
    ADD COLUMN assigned_by uuid REFERENCES users (id),
    ADD COLUMN ended_by    uuid REFERENCES users (id);
CREATE INDEX ix_staff_assignments_assigned_by ON domestic_staff_flat_assignments (assigned_by, assigned_at)
    WHERE assigned_by IS NOT NULL;

-- ------------------------------------------------------------------------------------------- permissions

-- The matrix lists society permissions in a unique order: make room for STAFF_APPROVE right after STAFF_EDIT (27).
UPDATE permissions SET sort_order = sort_order + 1 WHERE sort_order >= 28 AND sort_order < 100;

INSERT INTO permissions (code, description, module_code, action, scope, sort_order) VALUES
    ('STAFF_APPROVE',      'Approve or reject domestic help registered by residents', 'DOMESTIC_HELP', 'APPROVE', 'SOCIETY',      28),
    ('STAFF_REGISTER_OWN', 'Add domestic help to own flat and remove them from it',  'RESIDENT_APP',  'USE',     'RESIDENT_APP', 120);

-- Whoever may register domestic help directly may approve what residents register: the same power, decided later.
-- That covers the platform, Society Admins, the templates and custom roles holding STAFF_CREATE.
INSERT INTO role_permissions (role_code, permission_code)
SELECT DISTINCT rp.role_code, 'STAFF_APPROVE'
FROM role_permissions rp
WHERE rp.permission_code = 'STAFF_CREATE'
ON CONFLICT DO NOTHING;

-- Society Admins and the platform hold every society permission.
INSERT INTO role_permissions (role_code, permission_code)
SELECT r.code, 'STAFF_APPROVE'
FROM roles r
WHERE r.code IN ('SUPER_ADMIN', 'SOCIETY_ADMIN')
ON CONFLICT DO NOTHING;

INSERT INTO role_permissions (role_code, permission_code) VALUES ('RESIDENT', 'STAFF_REGISTER_OWN')
ON CONFLICT DO NOTHING;

-- Open role editors must reload before saving (optimistic locking on roles.version).
UPDATE roles SET version = version + 1, updated_at = now()
WHERE code IN (SELECT role_code FROM role_permissions WHERE permission_code IN ('STAFF_APPROVE', 'STAFF_REGISTER_OWN'));
