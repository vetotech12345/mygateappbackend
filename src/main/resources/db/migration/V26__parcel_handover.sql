-- V26: parcel handover (Part 2 §22).
--
-- A parcel kept for a flat at the security desk: logged by a guard, or kept when a resident asked to leave a delivery
-- at the gate. The flat's residents collect it with a 6-digit collection code that the app shows them. The code is not
-- stored: the server derives it from the parcel id and code_version with a secret key, so a new code is a new version.
-- Wrong codes are counted (code_failures); too many block the code until a resident asks for a new one.
-- A parcel ends as COLLECTED (handed over with the code) or RETURNED (given back to the courier).
-- storage/locker_ref prepare a parcel locker connection (none yet): a parcel in a locker is collected at the locker.

CREATE TABLE parcels (
    id                uuid         PRIMARY KEY,
    society_id        uuid         NOT NULL REFERENCES societies (id),
    flat_id           uuid         NOT NULL,
    gate_id           uuid         NOT NULL,
    delivery_id       uuid         REFERENCES deliveries (id),
    courier           varchar(60)  NOT NULL,
    package_count     int          NOT NULL DEFAULT 1 CHECK (package_count BETWEEN 1 AND 20),
    description       varchar(200),
    status            varchar(20)  NOT NULL CHECK (status IN ('RECEIVED', 'COLLECTED', 'RETURNED')),
    storage           varchar(10)  NOT NULL DEFAULT 'DESK' CHECK (storage IN ('DESK', 'LOCKER')),
    locker_ref        varchar(60),
    received_at       timestamptz  NOT NULL,
    received_by       uuid         REFERENCES users (id),
    code_version      int          NOT NULL DEFAULT 1 CHECK (code_version > 0),
    code_failures     int          NOT NULL DEFAULT 0 CHECK (code_failures >= 0),
    closed_at         timestamptz,
    closed_by         uuid         REFERENCES users (id),
    closed_gate_id    uuid         REFERENCES society_gates (id),
    collected_by_name varchar(60),
    return_reason     varchar(200),
    anonymized_at     timestamptz,
    created_at        timestamptz  NOT NULL,
    updated_at        timestamptz  NOT NULL,
    version           bigint       NOT NULL DEFAULT 0,
    CONSTRAINT fk_parcels_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id),
    CONSTRAINT fk_parcels_gate FOREIGN KEY (gate_id, society_id) REFERENCES society_gates (id, society_id),
    CONSTRAINT ck_parcels_closed CHECK ((status = 'RECEIVED') = (closed_at IS NULL)),
    CONSTRAINT ck_parcels_returned CHECK ((status = 'RETURNED') = (return_reason IS NOT NULL)),
    CONSTRAINT ck_parcels_collected_by CHECK (status = 'COLLECTED' OR collected_by_name IS NULL),
    CONSTRAINT ck_parcels_locker CHECK ((storage = 'LOCKER') = (locker_ref IS NOT NULL))
);
-- One parcel per delivery left at the gate.
CREATE UNIQUE INDEX uq_parcels_delivery ON parcels (delivery_id) WHERE delivery_id IS NOT NULL;
CREATE INDEX ix_parcels_society_status ON parcels (society_id, status, received_at DESC);
CREATE INDEX ix_parcels_flat ON parcels (flat_id, received_at DESC);
CREATE INDEX ix_parcels_closed ON parcels (closed_at) WHERE anonymized_at IS NULL AND closed_at IS NOT NULL;

-- History of each parcel, append-only like the other gate histories.
CREATE TABLE parcel_events (
    id            uuid         PRIMARY KEY,
    parcel_id     uuid         NOT NULL REFERENCES parcels (id) ON DELETE CASCADE,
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
CREATE INDEX ix_parcel_events_parcel ON parcel_events (parcel_id, occurred_at);
CREATE INDEX ix_parcel_events_actor ON parcel_events (actor_user_id, occurred_at DESC);
CREATE TRIGGER trg_parcel_events_immutable BEFORE UPDATE ON parcel_events
    FOR EACH ROW EXECUTE FUNCTION forbid_row_update();
