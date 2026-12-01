-- Amenity booking and maintenance bills used by the Flutter app (contract: mygateapp/docs/AMENITY_BILLING_API.md).
--   amenities : bookable facilities with opening hours and fixed-length slots; one booking holds one slot
--   billing   : monthly maintenance bills per flat, with line items and payments recorded by the society office

-- ------------------------------------------------------------------ amenities

CREATE TABLE amenities (
    id                    uuid          PRIMARY KEY,
    society_id            uuid          NOT NULL REFERENCES societies (id),
    name                  varchar(60)   NOT NULL,
    description           varchar(500)  NOT NULL DEFAULT '',
    location              varchar(80),
    -- Slots of a day run from opens_at in steps of slot_minutes; the last one ends at or before closes_at
    -- (society time zone).
    opens_at              time          NOT NULL,
    closes_at             time          NOT NULL,
    slot_minutes          int           NOT NULL CHECK (slot_minutes BETWEEN 15 AND 720),
    max_guests            int           NOT NULL CHECK (max_guests BETWEEN 1 AND 500),
    max_advance_days      int           NOT NULL CHECK (max_advance_days BETWEEN 0 AND 90),
    fee                   numeric(12,2) NOT NULL DEFAULT 0 CHECK (fee >= 0),
    currency              varchar(3)    NOT NULL DEFAULT 'INR',
    requires_approval     boolean       NOT NULL DEFAULT false,
    cancel_cutoff_minutes int           NOT NULL DEFAULT 120 CHECK (cancel_cutoff_minutes BETWEEN 0 AND 10080),
    rules                 text,
    active                boolean       NOT NULL DEFAULT true,
    created_at            timestamptz   NOT NULL,
    updated_at            timestamptz   NOT NULL,
    version               bigint        NOT NULL DEFAULT 0,
    CONSTRAINT ck_amenities_hours CHECK (closes_at > opens_at),
    CONSTRAINT uq_amenities_name UNIQUE (society_id, name)
);

-- COMPLETED is not stored: a CONFIRMED booking whose end has passed is reported as COMPLETED.
CREATE TABLE amenity_bookings (
    id                    uuid          PRIMARY KEY,
    society_id            uuid          NOT NULL REFERENCES societies (id),
    amenity_id            uuid          NOT NULL REFERENCES amenities (id),
    flat_id               uuid          NOT NULL,
    starts_at             timestamptz   NOT NULL,
    ends_at               timestamptz   NOT NULL,
    guests                int           NOT NULL CHECK (guests >= 1),
    status                varchar(20)   NOT NULL CHECK (status IN ('PENDING', 'CONFIRMED', 'REJECTED', 'CANCELLED')),
    -- Copied from the amenity when booked, so later changes to the amenity do not move them.
    fee                   numeric(12,2) NOT NULL CHECK (fee >= 0),
    currency              varchar(3)    NOT NULL,
    cancel_cutoff_minutes int           NOT NULL,
    note                  varchar(200),
    rejection_reason      varchar(200),
    booked_by             uuid          NOT NULL REFERENCES users (id),
    decided_by            uuid          REFERENCES users (id),
    decided_at            timestamptz,
    cancelled_by          uuid          REFERENCES users (id),
    cancelled_at          timestamptz,
    created_at            timestamptz   NOT NULL,
    updated_at            timestamptz   NOT NULL,
    version               bigint        NOT NULL DEFAULT 0,
    CONSTRAINT fk_amenity_bookings_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id),
    CONSTRAINT ck_amenity_bookings_window CHECK (ends_at > starts_at)
);
-- One holder per slot. Bookings of an amenity are serialised by locking the amenity row; this is the backstop.
CREATE UNIQUE INDEX ux_amenity_bookings_slot ON amenity_bookings (amenity_id, starts_at)
    WHERE status IN ('PENDING', 'CONFIRMED');
CREATE INDEX ix_amenity_bookings_flat ON amenity_bookings (flat_id, starts_at);
CREATE INDEX ix_amenity_bookings_society ON amenity_bookings (society_id, starts_at);

-- -------------------------------------------------------------------- billing

CREATE TABLE maintenance_bills (
    id          uuid          PRIMARY KEY,
    society_id  uuid          NOT NULL REFERENCES societies (id),
    flat_id     uuid          NOT NULL,
    bill_number varchar(60)   NOT NULL,
    -- First day of the billing month.
    period      date          NOT NULL CHECK (EXTRACT(DAY FROM period) = 1),
    issued_at   timestamptz   NOT NULL,
    due_date    date          NOT NULL,
    total       numeric(12,2) NOT NULL CHECK (total > 0),
    paid        numeric(12,2) NOT NULL DEFAULT 0 CHECK (paid >= 0),
    currency    varchar(3)    NOT NULL DEFAULT 'INR',
    status      varchar(20)   NOT NULL CHECK (status IN ('UNPAID', 'PARTIALLY_PAID', 'PAID', 'WAIVED')),
    note        varchar(200),
    created_by  uuid          REFERENCES users (id),
    created_at  timestamptz   NOT NULL,
    updated_at  timestamptz   NOT NULL,
    version     bigint        NOT NULL DEFAULT 0,
    CONSTRAINT fk_maintenance_bills_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id),
    CONSTRAINT uq_maintenance_bills_number UNIQUE (society_id, bill_number),
    CONSTRAINT uq_maintenance_bills_period UNIQUE (flat_id, period),
    CONSTRAINT ck_maintenance_bills_paid CHECK (paid <= total),
    CONSTRAINT ck_maintenance_bills_due CHECK (due_date >= period)
);
CREATE INDEX ix_maintenance_bills_flat_due ON maintenance_bills (flat_id, due_date);
CREATE INDEX ix_maintenance_bills_society_status ON maintenance_bills (society_id, status, due_date);

CREATE TABLE maintenance_bill_lines (
    bill_id  uuid          NOT NULL REFERENCES maintenance_bills (id) ON DELETE CASCADE,
    position int           NOT NULL,
    label    varchar(80)   NOT NULL,
    amount   numeric(12,2) NOT NULL,
    PRIMARY KEY (bill_id, position)
);

-- Payments are a financial record: never changed once written.
CREATE TABLE maintenance_bill_payments (
    id          uuid          PRIMARY KEY,
    bill_id     uuid          NOT NULL REFERENCES maintenance_bills (id),
    society_id  uuid          NOT NULL REFERENCES societies (id),
    amount      numeric(12,2) NOT NULL CHECK (amount > 0),
    paid_at     timestamptz   NOT NULL,
    method      varchar(20)   NOT NULL CHECK (method IN ('UPI', 'CASH', 'CHEQUE', 'BANK_TRANSFER', 'ONLINE')),
    reference   varchar(60),
    recorded_by uuid          REFERENCES users (id),
    created_at  timestamptz   NOT NULL
);
CREATE INDEX ix_maintenance_bill_payments_bill ON maintenance_bill_payments (bill_id, paid_at);
CREATE TRIGGER trg_maintenance_bill_payments_immutable BEFORE UPDATE ON maintenance_bill_payments
    FOR EACH ROW EXECUTE FUNCTION forbid_row_update();

-- ---------------------------------------------------------------- permissions

INSERT INTO permissions (code, description) VALUES
    ('AMENITY_BOOK',   'View amenities and book or cancel amenity slots for own flat'),
    ('AMENITY_MANAGE', 'Create and change amenities, see all bookings and approve or reject them'),
    ('BILL_VIEW_OWN',  'View maintenance bills and payments of own flat'),
    ('BILLING_MANAGE', 'Issue maintenance bills, record payments and waive bills');

INSERT INTO role_permissions (role_code, permission_code)
SELECT r.code, p.code
FROM (VALUES ('SUPER_ADMIN'), ('SOCIETY_ADMIN')) AS r (code)
CROSS JOIN permissions p
WHERE p.code IN ('AMENITY_MANAGE', 'BILLING_MANAGE');

INSERT INTO role_permissions (role_code, permission_code) VALUES
    ('RESIDENT', 'AMENITY_BOOK'),
    ('RESIDENT', 'BILL_VIEW_OWN');
