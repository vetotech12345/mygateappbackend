-- V16: the society office (dashboard staff) on emergency alerts, polls & events and gate passes.
--
-- Until now these were resident-app and guard-app features only. Staff roles get:
--   EMERGENCY_ALERT_VIEW    see every SOS of the society
--   EMERGENCY_ALERT_MANAGE  acknowledge and resolve an SOS from the office (guards keep EMERGENCY_RESPOND)
--   GATE_PASS_LOG_VIEW      read the gate pass and kid exit pass log (read-only)
--   COMMUNITY_VIEW          see the society's polls and events
--   COMMUNITY_MODERATE      close a poll early and cancel an event (with a reason for residents)
--
-- V14 removed the empty EMERGENCY_ALERTS module when EMERGENCY_RESPOND moved to the guard app; it comes back with the
-- staff codes.

-- ------------------------------------------------------------------------------------------------ modules

INSERT INTO permission_modules (code, name, group_code, group_name, sort_order) VALUES
    ('EMERGENCY_ALERTS', 'Emergency alerts (SOS)',  'SECURITY_MANAGEMENT', 'Security Management', 430),
    ('GATE_PASSES',      'Gate & kid exit passes',  'SECURITY_MANAGEMENT', 'Security Management', 440),
    ('COMMUNITY',        'Polls & events',          'COMMUNICATION',       'Communication',       820);

-- ------------------------------------------------------------------------------------------------ permissions

INSERT INTO permissions (code, description, module_code, action, scope, sort_order) VALUES
    ('EMERGENCY_ALERT_VIEW',   'View the society''s emergency alerts (SOS)',              'EMERGENCY_ALERTS', 'VIEW',   'SOCIETY', 62),
    ('EMERGENCY_ALERT_MANAGE', 'Acknowledge and resolve emergency alerts from the office', 'EMERGENCY_ALERTS', 'MANAGE', 'SOCIETY', 63),
    ('GATE_PASS_LOG_VIEW',     'View the gate pass and kid exit pass log',                 'GATE_PASSES',      'VIEW',   'SOCIETY', 64),
    ('COMMUNITY_VIEW',         'View the society''s polls and events',                    'COMMUNITY',        'VIEW',   'SOCIETY', 65),
    ('COMMUNITY_MODERATE',     'Close polls early and cancel events',                      'COMMUNITY',        'MANAGE', 'SOCIETY', 66);

-- ------------------------------------------------------------------------------------------------ grants

-- Society Admins and the platform hold every society permission (so they can hand out every template).
INSERT INTO role_permissions (role_code, permission_code)
SELECT r.code, p.code
FROM roles r CROSS JOIN permissions p
WHERE r.code IN ('SUPER_ADMIN', 'SOCIETY_ADMIN')
  AND p.code IN ('EMERGENCY_ALERT_VIEW', 'EMERGENCY_ALERT_MANAGE', 'GATE_PASS_LOG_VIEW', 'COMMUNITY_VIEW', 'COMMUNITY_MODERATE')
ON CONFLICT DO NOTHING;

-- Templates, by what each role is described to do.
INSERT INTO role_permissions (role_code, permission_code)
SELECT v.role_code, v.permission_code
FROM (VALUES
    ('SOCIETY_MANAGER',  'EMERGENCY_ALERT_VIEW'),
    ('SOCIETY_MANAGER',  'EMERGENCY_ALERT_MANAGE'),
    ('SOCIETY_MANAGER',  'GATE_PASS_LOG_VIEW'),
    ('SOCIETY_MANAGER',  'COMMUNITY_VIEW'),
    ('SOCIETY_MANAGER',  'COMMUNITY_MODERATE'),
    ('SECURITY_ADMIN',   'EMERGENCY_ALERT_VIEW'),
    ('SECURITY_ADMIN',   'EMERGENCY_ALERT_MANAGE'),
    ('SECURITY_ADMIN',   'GATE_PASS_LOG_VIEW'),
    ('SECURITY_MANAGER', 'EMERGENCY_ALERT_VIEW'),
    ('SECURITY_MANAGER', 'EMERGENCY_ALERT_MANAGE'),
    ('SECURITY_MANAGER', 'GATE_PASS_LOG_VIEW'),
    ('COMMUNITY_ADMIN',  'COMMUNITY_VIEW'),
    ('COMMUNITY_ADMIN',  'COMMUNITY_MODERATE'),
    ('SECRETARY',        'COMMUNITY_VIEW'),
    ('SECRETARY',        'COMMUNITY_MODERATE'),
    ('PRESIDENT',        'EMERGENCY_ALERT_VIEW'),
    ('PRESIDENT',        'GATE_PASS_LOG_VIEW'),
    ('PRESIDENT',        'COMMUNITY_VIEW'),
    ('READ_ONLY_ADMIN',  'EMERGENCY_ALERT_VIEW'),
    ('READ_ONLY_ADMIN',  'GATE_PASS_LOG_VIEW'),
    ('READ_ONLY_ADMIN',  'COMMUNITY_VIEW')
) AS v (role_code, permission_code)
JOIN roles r ON r.code = v.role_code
ON CONFLICT DO NOTHING;

-- Open role editors must reload before saving (optimistic locking on roles.version).
UPDATE roles SET version = version + 1, updated_at = now()
WHERE code IN ('SUPER_ADMIN', 'SOCIETY_ADMIN', 'SOCIETY_MANAGER', 'SECURITY_ADMIN', 'SECURITY_MANAGER', 'COMMUNITY_ADMIN',
               'SECRETARY', 'PRESIDENT', 'READ_ONLY_ADMIN');

-- ------------------------------------------------------------------------------------------------ moderation

-- Who closed a poll early (its creator, or the office) and who cancelled an event, and why.
ALTER TABLE polls ADD COLUMN closed_early_by uuid REFERENCES users (id);
UPDATE polls SET closed_early_by = created_by WHERE closed_early_at IS NOT NULL;

ALTER TABLE society_events
    ADD COLUMN cancelled_by        uuid REFERENCES users (id),
    ADD COLUMN cancellation_reason varchar(200);
UPDATE society_events SET cancelled_by = organizer_id WHERE cancelled_at IS NOT NULL;
