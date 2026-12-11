-- V21: guard offline mode.
--
-- When the gate phone loses the network it keeps working for exits only: a visitor, delivery agent or domestic help
-- leaving is recorded on the phone and sent here in batches once the network is back. Exits never let anyone in, so
-- they are the only gate actions that can wait; entries, pass checks and approvals always need the server (revoked
-- passes, approvals and society rules are checked there).
--
-- Every action the phone sends is kept: client_action_id (made on the phone) makes a resent batch harmless, and the
-- office can see what was recorded offline, when it happened and when it arrived, and what was refused and why.

CREATE TABLE gate_offline_actions (
    id               uuid         PRIMARY KEY,
    society_id       uuid         NOT NULL,
    guard_id         uuid         NOT NULL,
    guard_user_id    uuid         NOT NULL REFERENCES users (id),
    guard_name       varchar(120) NOT NULL,
    client_action_id varchar(64)  NOT NULL,
    action_type      varchar(20)  NOT NULL,
    target_id        uuid         NOT NULL,
    gate_id          uuid         REFERENCES society_gates (id),
    -- When the guard recorded it on the phone (the phone's clock) and the time applied (never in the future).
    occurred_at      timestamptz  NOT NULL,
    applied_at       timestamptz,
    received_at      timestamptz  NOT NULL,
    outcome          varchar(12)  NOT NULL,
    error_code       varchar(60),
    message          varchar(300),
    CONSTRAINT fk_gate_offline_actions_guard FOREIGN KEY (guard_id, society_id) REFERENCES security_guards (id, society_id),
    CONSTRAINT uq_gate_offline_actions_client UNIQUE (guard_id, client_action_id),
    CONSTRAINT ck_gate_offline_actions_type CHECK (action_type IN ('VISITOR_EXIT', 'DELIVERY_EXIT', 'STAFF_EXIT')),
    CONSTRAINT ck_gate_offline_actions_outcome CHECK (outcome IN ('APPLIED', 'ALREADY_DONE', 'REJECTED')),
    CONSTRAINT ck_gate_offline_actions_result CHECK (
        (outcome = 'REJECTED' AND error_code IS NOT NULL AND applied_at IS NULL)
        OR (outcome <> 'REJECTED' AND error_code IS NULL))
);

CREATE INDEX ix_gate_offline_actions_society ON gate_offline_actions (society_id, received_at DESC);
