-- V23: advanced maintenance billing (master prompt section 18).
--
--   * Billing settings per society: a late fee policy (none, a flat amount or a percentage of the unpaid charges,
--     after a grace period, once or every month, with an optional cap) and the bill reminder schedule. A society
--     without a row uses the defaults: no late fee, reminders 3 days before, on and 7 days after the due date.
--   * Late fees: a background job charges them to overdue bills as bill lines of kind LATE_FEE (so the bill total,
--     the balance, online payments and older app versions stay consistent) and records each charge in
--     maintenance_bill_late_fees. The office can waive a charge that is not paid yet (BILL_WAIVE).
--   * Reminders: the job notifies the flat on the days of the schedule; one row per bill and day makes it idempotent.
--   * Receipts: every payment gets an immutable receipt (number, snapshot of what was paid), shown in the app and as
--     a PDF. Existing payments are given receipts below, numbered in the order they were paid.
--
-- No row is deleted. Nothing is charged by this migration: late fees start only after an office sets a policy, and
-- only for bills due on or after the day the policy takes effect.

-- ------------------------------------------------------------------------------------------------ settings

CREATE TABLE society_billing_settings (
    society_id              uuid          PRIMARY KEY REFERENCES societies (id),
    late_fee_type           varchar(10)   NOT NULL DEFAULT 'NONE',
    -- FLAT: rupees per charge. PERCENT: percent of the unpaid charges (late fees excluded) per charge.
    late_fee_value          numeric(12,2) NOT NULL DEFAULT 0,
    -- Days after the due date before the first charge: due on the 10th with 5 grace days -> charged on the 16th.
    late_fee_grace_days     integer       NOT NULL DEFAULT 0,
    -- ONCE: one charge per bill. MONTHLY: another charge every month the bill stays unpaid.
    late_fee_repeat         varchar(10)   NOT NULL DEFAULT 'ONCE',
    -- Most a single bill can be charged in late fees (waived charges count), NULL = no cap.
    late_fee_cap            numeric(12,2),
    -- Bills due before this day are never charged: a new or stricter policy does not reach back.
    late_fee_effective_from date,
    reminders_enabled       boolean       NOT NULL DEFAULT true,
    -- Days relative to the due date, ascending: -3 = three days before, 0 = on the day, 7 = a week after.
    reminder_offsets        varchar(40)   NOT NULL DEFAULT '-3,0,7',
    updated_by              uuid          REFERENCES users (id),
    created_at              timestamptz   NOT NULL,
    updated_at              timestamptz   NOT NULL,
    version                 bigint        NOT NULL DEFAULT 0,
    CONSTRAINT ck_billing_settings_type CHECK (late_fee_type IN ('NONE', 'FLAT', 'PERCENT')),
    CONSTRAINT ck_billing_settings_repeat CHECK (late_fee_repeat IN ('ONCE', 'MONTHLY')),
    CONSTRAINT ck_billing_settings_value CHECK (late_fee_value >= 0
        AND (late_fee_type = 'NONE' OR late_fee_value > 0)
        AND (late_fee_type <> 'PERCENT' OR late_fee_value <= 25)),
    CONSTRAINT ck_billing_settings_effective CHECK (late_fee_type = 'NONE' OR late_fee_effective_from IS NOT NULL),
    CONSTRAINT ck_billing_settings_grace CHECK (late_fee_grace_days BETWEEN 0 AND 90),
    CONSTRAINT ck_billing_settings_cap CHECK (late_fee_cap IS NULL OR late_fee_cap > 0),
    -- Up to 6 offsets between -30 and 60, e.g. "-3,0,7"; an empty schedule is reminders_enabled = false.
    CONSTRAINT ck_billing_settings_offsets CHECK (reminder_offsets ~ '^-?[0-9]{1,2}(,-?[0-9]{1,2}){0,5}$')
);

-- ----------------------------------------------------------------------------------------------- late fees

-- A bill line is a charge the office issued or a late fee the job added (always the last lines of the bill).
ALTER TABLE maintenance_bill_lines
    ADD COLUMN kind        varchar(10) NOT NULL DEFAULT 'CHARGE',
    ADD COLUMN late_fee_id uuid;
ALTER TABLE maintenance_bill_lines
    ADD CONSTRAINT ck_maintenance_bill_lines_kind CHECK (kind IN ('CHARGE', 'LATE_FEE')),
    ADD CONSTRAINT ck_maintenance_bill_lines_late_fee CHECK ((kind = 'LATE_FEE') = (late_fee_id IS NOT NULL));

CREATE TABLE maintenance_bill_late_fees (
    id          uuid          PRIMARY KEY,
    society_id  uuid          NOT NULL REFERENCES societies (id),
    bill_id     uuid          NOT NULL REFERENCES maintenance_bills (id),
    -- Month of lateness: 1 for the first charge, 2 for a month later (MONTHLY), ... Never charged twice; a month the
    -- job missed for more than a week is skipped, not charged late.
    charge_no   integer       NOT NULL CHECK (charge_no BETWEEN 1 AND 120),
    -- The day the policy charged it (the job may run later, e.g. after downtime).
    charged_on  date          NOT NULL,
    amount      numeric(12,2) NOT NULL CHECK (amount > 0),
    -- How it was worked out: a percentage of the unpaid charges (base_amount) at the time, or NULL for a flat fee.
    -- A cap may have made the amount smaller.
    percent     numeric(5,2)  CHECK (percent IS NULL OR (percent > 0 AND percent <= 25)),
    base_amount numeric(12,2) CHECK (base_amount IS NULL OR base_amount > 0),
    status      varchar(10)   NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'WAIVED')),
    waived_by   uuid          REFERENCES users (id),
    waived_at   timestamptz,
    waive_note  varchar(200),
    created_at  timestamptz   NOT NULL,
    updated_at  timestamptz   NOT NULL,
    version     bigint        NOT NULL DEFAULT 0,
    CONSTRAINT uq_maintenance_bill_late_fees_charge UNIQUE (bill_id, charge_no),
    CONSTRAINT ck_maintenance_bill_late_fees_basis CHECK ((percent IS NULL) = (base_amount IS NULL)),
    CONSTRAINT ck_maintenance_bill_late_fees_waived CHECK ((status = 'WAIVED') = (waived_at IS NOT NULL))
);
CREATE INDEX ix_maintenance_bill_late_fees_society ON maintenance_bill_late_fees (society_id, charged_on);

-- The day the late fee job should look at the bill again (NULL: as soon as it can be late; 9999-12-31: never, e.g. a
-- one-time fee was charged). Job bookkeeping only, written with plain SQL and not mapped by the application, so a
-- bill saved by a request never overwrites it. Changing the policy sets it back to NULL for unsettled bills.
ALTER TABLE maintenance_bills ADD COLUMN late_fee_next_on date;
CREATE INDEX ix_maintenance_bills_late_fee_next ON maintenance_bills (society_id, due_date, late_fee_next_on)
    WHERE status IN ('UNPAID', 'PARTIALLY_PAID');

-- The application never deletes a late fee (a waiver keeps the row). The cascade only lets the demo-data purge script
-- remove a society: bills <- late fees <- lines -> bills would otherwise be a cycle it cannot delete.
ALTER TABLE maintenance_bill_lines
    ADD CONSTRAINT fk_maintenance_bill_lines_late_fee FOREIGN KEY (late_fee_id)
        REFERENCES maintenance_bill_late_fees (id) ON DELETE CASCADE;

-- ----------------------------------------------------------------------------------------------- reminders

-- One reminder per bill and schedule day, whatever the schedule becomes later.
CREATE TABLE maintenance_bill_reminders (
    bill_id     uuid        NOT NULL REFERENCES maintenance_bills (id) ON DELETE CASCADE,
    offset_days integer     NOT NULL,
    sent_at     timestamptz NOT NULL,
    PRIMARY KEY (bill_id, offset_days)
);
-- (The reminder job finds unsettled bills by society and due date through ix_maintenance_bills_late_fee_next.)

-- ------------------------------------------------------------------------------------------------ receipts

-- What a payment receipt says, written once when the payment is recorded: later renames do not rewrite it.
CREATE TABLE maintenance_bill_receipts (
    id               uuid          PRIMARY KEY,
    society_id       uuid          NOT NULL REFERENCES societies (id),
    payment_id       uuid          NOT NULL REFERENCES maintenance_bill_payments (id),
    bill_id          uuid          NOT NULL REFERENCES maintenance_bills (id),
    flat_id          uuid          NOT NULL,
    -- e.g. GREENWOOD-MR-2026-1001 (society code, year of payment, counter MAINTENANCE_RECEIPT).
    receipt_number   varchar(40)   NOT NULL,
    issued_at        timestamptz   NOT NULL,
    society_name     varchar(120)  NOT NULL,
    society_address  varchar(400)  NOT NULL,
    flat_label       varchar(80)   NOT NULL,
    -- Who paid online (NULL for payments the office recorded: the receipt is made out to the flat).
    payer_name       varchar(80),
    bill_number      varchar(60)   NOT NULL,
    bill_period      date          NOT NULL,
    amount           numeric(12,2) NOT NULL CHECK (amount > 0),
    currency         varchar(3)    NOT NULL,
    method           varchar(20)   NOT NULL CHECK (method IN ('UPI', 'CASH', 'CHEQUE', 'BANK_TRANSFER', 'ONLINE')),
    reference        varchar(60),
    paid_at          timestamptz   NOT NULL,
    -- The bill after this payment.
    bill_total       numeric(12,2) NOT NULL,
    balance_after    numeric(12,2) NOT NULL CHECK (balance_after >= 0),
    -- The office user who recorded it; NULL for online payments.
    received_by_name varchar(80),
    CONSTRAINT uq_maintenance_bill_receipts_payment UNIQUE (payment_id),
    CONSTRAINT uq_maintenance_bill_receipts_number UNIQUE (society_id, receipt_number),
    CONSTRAINT fk_maintenance_bill_receipts_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id)
);
CREATE INDEX ix_maintenance_bill_receipts_bill ON maintenance_bill_receipts (bill_id);

CREATE TRIGGER trg_maintenance_bill_receipts_immutable BEFORE UPDATE ON maintenance_bill_receipts
    FOR EACH ROW EXECUTE FUNCTION forbid_row_update();

-- Payment history: newest first, per society.
CREATE INDEX ix_maintenance_bill_payments_society_paid ON maintenance_bill_payments (society_id, paid_at DESC);

-- Receipts for the payments recorded before this version, numbered per society in the order they were paid.
INSERT INTO maintenance_bill_receipts (id, society_id, payment_id, bill_id, flat_id, receipt_number, issued_at,
                                       society_name, society_address, flat_label, payer_name, bill_number, bill_period,
                                       amount, currency, method, reference, paid_at, bill_total, balance_after,
                                       received_by_name)
SELECT gen_random_uuid(), p.society_id, p.id, b.id, b.flat_id,
       s.code || '-MR-' || EXTRACT(YEAR FROM p.paid_at AT TIME ZONE s.time_zone)::int || '-'
           || (1000 + ROW_NUMBER() OVER (PARTITION BY p.society_id ORDER BY p.paid_at, p.created_at, p.id)),
       p.created_at,
       s.name,
       LEFT(concat_ws(', ', s.address_line1, s.address_line2, s.city, s.state || ' ' || s.pin_code), 400),
       LEFT(t.code || '-' || COALESCE(w.name || '-', '') || f.flat_number, 80),
       NULL,
       b.bill_number, b.period, p.amount, b.currency, p.method, p.reference, p.paid_at, b.total,
       GREATEST(b.total - SUM(p.amount) OVER (PARTITION BY p.bill_id ORDER BY p.paid_at, p.created_at, p.id), 0),
       LEFT(u.name, 80)
FROM maintenance_bill_payments p
JOIN maintenance_bills b ON b.id = p.bill_id
JOIN societies s ON s.id = p.society_id
JOIN flats f ON f.id = b.flat_id
JOIN towers t ON t.id = f.tower_id
LEFT JOIN wings w ON w.id = f.wing_id
LEFT JOIN users u ON u.id = p.recorded_by;

-- The next receipt continues after the backfilled ones.
INSERT INTO society_counters (society_id, counter_name, current_value)
SELECT society_id, 'MAINTENANCE_RECEIPT', 1000 + COUNT(*) FROM maintenance_bill_payments GROUP BY society_id
ON CONFLICT (society_id, counter_name) DO NOTHING;

-- --------------------------------------------------------------------------------------------- permissions

-- The matrix lists society permissions in a unique order: make room for BILL_SETTINGS_MANAGE right after BILL_WAIVE.
UPDATE permissions SET sort_order = sort_order + 1
WHERE sort_order > (SELECT sort_order FROM permissions WHERE code = 'BILL_WAIVE') AND sort_order < 100;

INSERT INTO permissions (code, description, module_code, action, scope, sort_order)
SELECT 'BILL_SETTINGS_MANAGE', 'Set the late fee policy and the bill reminder schedule', 'MAINTENANCE_BILLS', 'MANAGE',
       'SOCIETY', sort_order + 1
FROM permissions WHERE code = 'BILL_WAIVE';

-- A late fee policy is a financial decision: whoever approves waivers sets it (the platform, Society Admins, the
-- Treasurer template and custom roles holding BILL_WAIVE).
INSERT INTO role_permissions (role_code, permission_code)
SELECT DISTINCT rp.role_code, 'BILL_SETTINGS_MANAGE'
FROM role_permissions rp
WHERE rp.permission_code = 'BILL_WAIVE'
ON CONFLICT DO NOTHING;

-- Society Admins and the platform hold every society permission.
INSERT INTO role_permissions (role_code, permission_code)
SELECT r.code, 'BILL_SETTINGS_MANAGE'
FROM roles r
WHERE r.code IN ('SUPER_ADMIN', 'SOCIETY_ADMIN')
ON CONFLICT DO NOTHING;

-- Open role editors must reload before saving (optimistic locking on roles.version).
UPDATE roles SET version = version + 1, updated_at = now()
WHERE code IN (SELECT role_code FROM role_permissions WHERE permission_code = 'BILL_SETTINGS_MANAGE');
