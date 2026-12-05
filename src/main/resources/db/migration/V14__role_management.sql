-- V14: role management API (configurable roles, phase 4).

-- 1. Roles get a surrogate uuid so the audit trail (audit_logs.entity_id is a uuid) can point at a role. The code stays
--    the key that memberships and grants use.
ALTER TABLE roles ADD COLUMN id uuid;
UPDATE roles SET id = gen_random_uuid();
ALTER TABLE roles
    ALTER COLUMN id SET NOT NULL,
    ALTER COLUMN id SET DEFAULT gen_random_uuid(),
    ADD CONSTRAINT uq_roles_id UNIQUE (id);

-- 2. EMERGENCY_RESPOND only works in the guard app: the emergency alert endpoints admit residents and guards, and
--    acknowledging an alert needs an on-site guard. On the Security Admin / Security Manager templates it did nothing,
--    and because Society Admins do not hold it they could not assign those templates (a role can only be handed out
--    by someone holding all of its permissions). It becomes a guard app permission held by GUARD only.
DELETE FROM role_permissions WHERE permission_code = 'EMERGENCY_RESPOND' AND role_code <> 'GUARD';
UPDATE permissions
SET module_code = 'GUARD_APP', action = 'USE', scope = 'GUARD_APP', sort_order = 205
WHERE code = 'EMERGENCY_RESPOND';
DELETE FROM permission_modules WHERE code = 'EMERGENCY_ALERTS';

-- 3. Member lists and member counts per role within a society.
CREATE INDEX ix_society_memberships_society_role ON society_memberships (society_id, role_code, status);
