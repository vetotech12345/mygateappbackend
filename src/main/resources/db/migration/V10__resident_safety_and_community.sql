-- Resident features used by the Flutter app (contract: mygateapp/docs/API_INTEGRATION.md):
--   household  : family members per flat with app access, pets
--   community  : polls, events, resident directory, app feedback
--   safety     : gate passes, kid exit passes, emergency alerts (SOS)

-- ------------------------------------------------------------------ household

-- A family member with app access signs in as a resident of the flat through a FAMILY flat membership.
ALTER TABLE flat_memberships DROP CONSTRAINT flat_memberships_occupancy_type_check;
ALTER TABLE flat_memberships ADD CONSTRAINT flat_memberships_occupancy_type_check
    CHECK (occupancy_type IN ('OWNER', 'TENANT', 'FAMILY'));

-- Family members belong to a flat (every resident of the flat sees the same list). flat_membership_id stays as
-- "added under": members of an ended membership are no longer listed.
ALTER TABLE family_members
    ADD COLUMN flat_id              uuid,
    ADD COLUMN minor                boolean NOT NULL DEFAULT false,
    ADD COLUMN app_access           boolean NOT NULL DEFAULT false,
    ADD COLUMN user_id              uuid REFERENCES users (id),
    ADD COLUMN access_membership_id uuid REFERENCES flat_memberships (id),
    ADD COLUMN created_by           uuid REFERENCES users (id);

UPDATE family_members f SET flat_id = m.flat_id FROM flat_memberships m WHERE m.id = f.flat_membership_id;
ALTER TABLE family_members ALTER COLUMN flat_id SET NOT NULL;
ALTER TABLE family_members ADD CONSTRAINT fk_family_members_flat
    FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id);

-- Relations were free text ("Spouse"); they are now the Flutter codes (SPOUSE).
UPDATE family_members SET relation = CASE UPPER(REPLACE(REPLACE(TRIM(relation), '-', '_'), ' ', '_'))
        WHEN 'SPOUSE' THEN 'SPOUSE' WHEN 'WIFE' THEN 'SPOUSE' WHEN 'HUSBAND' THEN 'SPOUSE'
        WHEN 'SON' THEN 'SON' WHEN 'DAUGHTER' THEN 'DAUGHTER' WHEN 'FATHER' THEN 'FATHER' WHEN 'MOTHER' THEN 'MOTHER'
        WHEN 'BROTHER' THEN 'BROTHER' WHEN 'SISTER' THEN 'SISTER'
        WHEN 'GRANDPARENT' THEN 'GRANDPARENT' WHEN 'GRANDFATHER' THEN 'GRANDPARENT' WHEN 'GRANDMOTHER' THEN 'GRANDPARENT'
        WHEN 'IN_LAW' THEN 'IN_LAW' WHEN 'INLAW' THEN 'IN_LAW' WHEN 'RELATIVE' THEN 'RELATIVE'
        ELSE 'OTHER' END;
ALTER TABLE family_members ADD CONSTRAINT ck_family_members_relation CHECK (relation IN
    ('SPOUSE', 'SON', 'DAUGHTER', 'FATHER', 'MOTHER', 'BROTHER', 'SISTER', 'GRANDPARENT', 'IN_LAW', 'RELATIVE', 'OTHER'));
ALTER TABLE family_members ADD CONSTRAINT ck_family_members_access CHECK (NOT app_access OR (mobile IS NOT NULL AND NOT minor));
CREATE INDEX ix_family_members_flat ON family_members (flat_id, created_at);
CREATE UNIQUE INDEX ux_family_members_access ON family_members (access_membership_id) WHERE access_membership_id IS NOT NULL;

CREATE TABLE pets (
    id               uuid         PRIMARY KEY,
    society_id       uuid         NOT NULL REFERENCES societies (id),
    flat_id          uuid         NOT NULL,
    name             varchar(30)  NOT NULL,
    species          varchar(10)  NOT NULL CHECK (species IN ('DOG', 'CAT', 'BIRD', 'RABBIT', 'OTHER')),
    breed            varchar(40),
    vaccinated_until date,
    notes            varchar(200),
    created_by       uuid         REFERENCES users (id),
    created_at       timestamptz  NOT NULL,
    updated_at       timestamptz  NOT NULL,
    CONSTRAINT fk_pets_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id)
);
CREATE INDEX ix_pets_flat ON pets (flat_id, created_at);

-- ------------------------------------------------------------------ community

-- Opt-in: other residents see the number in the directory only when this is true.
ALTER TABLE users ADD COLUMN directory_show_mobile boolean NOT NULL DEFAULT false;

CREATE TABLE app_feedback (
    id          uuid          PRIMARY KEY,
    user_id     uuid          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    society_id  uuid          REFERENCES societies (id),
    message     varchar(1000) NOT NULL,
    app_version varchar(20),
    platform    varchar(20),
    created_at  timestamptz   NOT NULL
);
CREATE INDEX ix_app_feedback_created ON app_feedback (created_at DESC);

CREATE TABLE polls (
    id              uuid         PRIMARY KEY,
    society_id      uuid         NOT NULL REFERENCES societies (id),
    question        varchar(200) NOT NULL,
    created_by      uuid         NOT NULL REFERENCES users (id),
    closes_at       timestamptz  NOT NULL,
    closed_early_at timestamptz,
    created_at      timestamptz  NOT NULL,
    updated_at      timestamptz  NOT NULL,
    version         bigint       NOT NULL DEFAULT 0
);
CREATE INDEX ix_polls_society_closes ON polls (society_id, closes_at);

CREATE TABLE poll_options (
    id       uuid        PRIMARY KEY,
    poll_id  uuid        NOT NULL REFERENCES polls (id) ON DELETE CASCADE,
    position int         NOT NULL,
    text     varchar(80) NOT NULL,
    CONSTRAINT uq_poll_options_position UNIQUE (poll_id, position)
);

-- One vote per resident, changeable while the poll is open.
CREATE TABLE poll_votes (
    poll_id   uuid        NOT NULL REFERENCES polls (id) ON DELETE CASCADE,
    user_id   uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    option_id uuid        NOT NULL REFERENCES poll_options (id) ON DELETE CASCADE,
    voted_at  timestamptz NOT NULL,
    PRIMARY KEY (poll_id, user_id)
);
CREATE INDEX ix_poll_votes_option ON poll_votes (option_id);

CREATE TABLE society_events (
    id           uuid          PRIMARY KEY,
    society_id   uuid          NOT NULL REFERENCES societies (id),
    title        varchar(80)   NOT NULL,
    description  varchar(1000) NOT NULL,
    category     varchar(20)   NOT NULL CHECK (category IN ('FESTIVAL', 'MEETING', 'SPORTS', 'KIDS', 'WORKSHOP', 'OTHER')),
    venue        varchar(80)   NOT NULL,
    starts_at    timestamptz   NOT NULL,
    ends_at      timestamptz   NOT NULL,
    organizer_id uuid          NOT NULL REFERENCES users (id),
    cancelled_at timestamptz,
    created_at   timestamptz   NOT NULL,
    updated_at   timestamptz   NOT NULL,
    version      bigint        NOT NULL DEFAULT 0,
    CONSTRAINT ck_society_events_window CHECK (ends_at > starts_at)
);
CREATE INDEX ix_society_events_society_ends ON society_events (society_id, ends_at);

CREATE TABLE event_rsvps (
    event_id   uuid        NOT NULL REFERENCES society_events (id) ON DELETE CASCADE,
    user_id    uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    people     int         NOT NULL CHECK (people BETWEEN 1 AND 10),
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (event_id, user_id)
);

-- --------------------------------------------------------------------- safety

CREATE TABLE gate_passes (
    id               uuid         PRIMARY KEY,
    society_id       uuid         NOT NULL REFERENCES societies (id),
    flat_id          uuid         NOT NULL,
    code             varchar(6)   NOT NULL,
    purpose          varchar(20)  NOT NULL CHECK (purpose IN ('SHIFTING', 'REPAIR', 'SALE', 'DONATION', 'OTHER')),
    carrier_name     varchar(60)  NOT NULL,
    carrier_mobile   varchar(15),
    vehicle_number   varchar(20),
    valid_from       timestamptz  NOT NULL,
    valid_until      timestamptz  NOT NULL,
    status           varchar(20)  NOT NULL CHECK (status IN ('ACTIVE', 'EXITED', 'REJECTED', 'CANCELLED', 'EXPIRED')),
    created_by       uuid         NOT NULL REFERENCES users (id),
    checked_at       timestamptz,
    checked_by       uuid         REFERENCES users (id),
    checked_by_name  varchar(80),
    gate_id          uuid         REFERENCES society_gates (id),
    rejection_reason varchar(200),
    closed_at        timestamptz,
    created_at       timestamptz  NOT NULL,
    updated_at       timestamptz  NOT NULL,
    version          bigint       NOT NULL DEFAULT 0,
    CONSTRAINT fk_gate_passes_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id),
    CONSTRAINT ck_gate_passes_window CHECK (valid_until > valid_from)
);
-- A code identifies one ACTIVE pass of the society; used passes keep their code for the guard's lookup.
CREATE UNIQUE INDEX ux_gate_passes_active_code ON gate_passes (society_id, code) WHERE status = 'ACTIVE';
CREATE INDEX ix_gate_passes_code ON gate_passes (society_id, code, created_at DESC);
CREATE INDEX ix_gate_passes_flat ON gate_passes (flat_id, created_at DESC);
CREATE INDEX ix_gate_passes_society_status ON gate_passes (society_id, status, valid_from);
CREATE INDEX ix_gate_passes_expiry ON gate_passes (valid_until) WHERE status = 'ACTIVE';

CREATE TABLE gate_pass_items (
    gate_pass_id uuid        NOT NULL REFERENCES gate_passes (id) ON DELETE CASCADE,
    position     int         NOT NULL,
    name         varchar(60) NOT NULL,
    quantity     int         NOT NULL CHECK (quantity BETWEEN 1 AND 99),
    PRIMARY KEY (gate_pass_id, position)
);

CREATE TABLE gate_pass_events (
    id            uuid         PRIMARY KEY,
    gate_pass_id  uuid         NOT NULL REFERENCES gate_passes (id) ON DELETE CASCADE,
    society_id    uuid         NOT NULL REFERENCES societies (id),
    event_type    varchar(30)  NOT NULL,
    status        varchar(20)  NOT NULL,
    title         varchar(150) NOT NULL,
    description   varchar(300),
    actor_user_id uuid         REFERENCES users (id),
    actor_name    varchar(80),
    gate_id       uuid         REFERENCES society_gates (id),
    occurred_at   timestamptz  NOT NULL
);
CREATE INDEX ix_gate_pass_events_pass ON gate_pass_events (gate_pass_id, occurred_at);
CREATE TRIGGER trg_gate_pass_events_immutable BEFORE UPDATE ON gate_pass_events
    FOR EACH ROW EXECUTE FUNCTION forbid_row_update();

CREATE TABLE kid_exit_passes (
    id                      uuid        PRIMARY KEY,
    society_id              uuid        NOT NULL REFERENCES societies (id),
    flat_id                 uuid        NOT NULL,
    -- family_members.id; no FK so the pass keeps its history after the member is removed.
    child_member_id         uuid        NOT NULL,
    child_name              varchar(60) NOT NULL,
    valid_from              timestamptz NOT NULL,
    valid_until             timestamptz NOT NULL,
    status                  varchar(20) NOT NULL CHECK (status IN ('ACTIVE', 'EXITED', 'RETURNED', 'CANCELLED', 'EXPIRED')),
    companion               varchar(80),
    note                    varchar(80),
    created_by              uuid        NOT NULL REFERENCES users (id),
    exit_at                 timestamptz,
    exit_gate_id            uuid        REFERENCES society_gates (id),
    exit_recorded_by        uuid        REFERENCES users (id),
    exit_recorded_by_name   varchar(80),
    return_at               timestamptz,
    return_gate_id          uuid        REFERENCES society_gates (id),
    return_recorded_by      uuid        REFERENCES users (id),
    return_recorded_by_name varchar(80),
    closed_at               timestamptz,
    created_at              timestamptz NOT NULL,
    updated_at              timestamptz NOT NULL,
    version                 bigint      NOT NULL DEFAULT 0,
    CONSTRAINT fk_kid_exit_passes_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id),
    CONSTRAINT ck_kid_exit_passes_window CHECK (valid_until > valid_from)
);
CREATE INDEX ix_kid_exit_passes_flat ON kid_exit_passes (flat_id, created_at DESC);
CREATE INDEX ix_kid_exit_passes_society_status ON kid_exit_passes (society_id, status, valid_from);
CREATE INDEX ix_kid_exit_passes_child ON kid_exit_passes (child_member_id, status);
CREATE INDEX ix_kid_exit_passes_expiry ON kid_exit_passes (valid_until) WHERE status = 'ACTIVE';

CREATE TABLE kid_pass_events (
    id            uuid         PRIMARY KEY,
    kid_pass_id   uuid         NOT NULL REFERENCES kid_exit_passes (id) ON DELETE CASCADE,
    society_id    uuid         NOT NULL REFERENCES societies (id),
    event_type    varchar(30)  NOT NULL,
    status        varchar(20)  NOT NULL,
    title         varchar(150) NOT NULL,
    description   varchar(300),
    actor_user_id uuid         REFERENCES users (id),
    actor_name    varchar(80),
    gate_id       uuid         REFERENCES society_gates (id),
    occurred_at   timestamptz  NOT NULL
);
CREATE INDEX ix_kid_pass_events_pass ON kid_pass_events (kid_pass_id, occurred_at);
CREATE TRIGGER trg_kid_pass_events_immutable BEFORE UPDATE ON kid_pass_events
    FOR EACH ROW EXECUTE FUNCTION forbid_row_update();

CREATE TABLE emergency_alerts (
    id              uuid         PRIMARY KEY,
    society_id      uuid         NOT NULL REFERENCES societies (id),
    flat_id         uuid         NOT NULL,
    category        varchar(20)  NOT NULL CHECK (category IN ('MEDICAL', 'FIRE', 'SECURITY', 'LIFT_STUCK', 'ANIMAL', 'OTHER')),
    status          varchar(20)  NOT NULL CHECK (status IN ('RAISED', 'ACKNOWLEDGED', 'RESPONDING', 'RESOLVED', 'CANCELLED')),
    note            varchar(200),
    raised_by       uuid         NOT NULL REFERENCES users (id),
    raised_at       timestamptz  NOT NULL,
    acknowledged_by uuid         REFERENCES users (id),
    acknowledged_at timestamptz,
    responding_at   timestamptz,
    closed_at       timestamptz,
    closed_by       uuid         REFERENCES users (id),
    closing_note    varchar(200),
    created_at      timestamptz  NOT NULL,
    updated_at      timestamptz  NOT NULL,
    version         bigint       NOT NULL DEFAULT 0,
    CONSTRAINT fk_emergency_alerts_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id)
);
-- At most one open alert per flat.
CREATE UNIQUE INDEX ux_emergency_alerts_open_flat ON emergency_alerts (flat_id)
    WHERE status IN ('RAISED', 'ACKNOWLEDGED', 'RESPONDING');
CREATE INDEX ix_emergency_alerts_society ON emergency_alerts (society_id, raised_at DESC);
CREATE INDEX ix_emergency_alerts_flat ON emergency_alerts (flat_id, raised_at DESC);

-- Household members told about the alert (snapshot taken when it was raised).
CREATE TABLE emergency_alert_notified (
    alert_id uuid        NOT NULL REFERENCES emergency_alerts (id) ON DELETE CASCADE,
    position int         NOT NULL,
    name     varchar(60) NOT NULL,
    PRIMARY KEY (alert_id, position)
);

CREATE TABLE emergency_alert_events (
    id            uuid         PRIMARY KEY,
    alert_id      uuid         NOT NULL REFERENCES emergency_alerts (id) ON DELETE CASCADE,
    society_id    uuid         NOT NULL REFERENCES societies (id),
    event_type    varchar(30)  NOT NULL,
    status        varchar(20)  NOT NULL,
    title         varchar(150) NOT NULL,
    description   varchar(300),
    actor_user_id uuid         REFERENCES users (id),
    actor_name    varchar(80),
    gate_id       uuid         REFERENCES society_gates (id),
    occurred_at   timestamptz  NOT NULL
);
CREATE INDEX ix_emergency_alert_events_alert ON emergency_alert_events (alert_id, occurred_at);
CREATE TRIGGER trg_emergency_alert_events_immutable BEFORE UPDATE ON emergency_alert_events
    FOR EACH ROW EXECUTE FUNCTION forbid_row_update();

-- ---------------------------------------------------------------- permissions

INSERT INTO permissions (code, description) VALUES
    ('COMMUNITY_PARTICIPATE', 'Take part in society polls and events and use the resident directory'),
    ('GATE_PASS_CREATE',      'Create and cancel gate passes for items leaving own flat'),
    ('KID_PASS_CREATE',       'Create and cancel kid exit passes for children of own flat'),
    ('EMERGENCY_RAISE',       'Raise and cancel emergency alerts (SOS) for own flat'),
    ('EMERGENCY_RESPOND',     'Acknowledge, respond to and resolve emergency alerts of the society');

INSERT INTO role_permissions (role_code, permission_code) VALUES
    ('RESIDENT', 'COMMUNITY_PARTICIPATE'),
    ('RESIDENT', 'GATE_PASS_CREATE'),
    ('RESIDENT', 'KID_PASS_CREATE'),
    ('RESIDENT', 'EMERGENCY_RAISE'),
    ('GUARD',    'EMERGENCY_RESPOND');
