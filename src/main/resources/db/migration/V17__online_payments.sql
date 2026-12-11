-- Online payments (Razorpay, one platform account) for maintenance bills and pending parking payments.
--
-- An order is created by a resident for one target (a bill or a PENDING parking payment). The amount always comes
-- from the server (the bill balance or the parking charge). A payment counts only after the server verified it with
-- the provider (checkout signature + payment fetched from the provider API, a signature-verified webhook, or the
-- reconciliation job). Captured money is never ignored: if the target was settled meanwhile, the order is kept as
-- PAID with settlement NEEDS_REFUND for the office to refund.

CREATE TABLE online_payment_orders (
    id                  uuid          PRIMARY KEY,
    society_id          uuid          NOT NULL REFERENCES societies (id),
    flat_id             uuid,
    user_id             uuid          NOT NULL REFERENCES users (id),
    purpose             varchar(30)   NOT NULL CHECK (purpose IN ('MAINTENANCE_BILL', 'PARKING_PAYMENT')),
    target_id           uuid          NOT NULL,
    description         varchar(200)  NOT NULL,
    amount              numeric(12,2) NOT NULL CHECK (amount > 0),
    currency            varchar(3)    NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    provider            varchar(20)   NOT NULL,
    provider_order_id   varchar(64)   NOT NULL,
    provider_payment_id varchar(64),
    status              varchar(20)   NOT NULL
        CHECK (status IN ('CREATED', 'PAID', 'FAILED', 'CANCELLED', 'EXPIRED', 'REFUND_PENDING', 'REFUNDED')),
    settlement          varchar(20)   NOT NULL DEFAULT 'NONE' CHECK (settlement IN ('NONE', 'APPLIED', 'NEEDS_REFUND')),
    method              varchar(30),
    verified_by         varchar(20)   CHECK (verified_by IS NULL OR verified_by IN ('CHECKOUT', 'WEBHOOK', 'RECONCILIATION')),
    failure_code        varchar(60),
    failure_reason      varchar(200),
    paid_at             timestamptz,
    refund_id           varchar(64),
    refunded_amount     numeric(12,2),
    refunded_at         timestamptz,
    -- An open checkout older than this is closed (EXPIRED) by the reconciliation job after a last provider check.
    expires_at          timestamptz   NOT NULL,
    created_at          timestamptz   NOT NULL,
    updated_at          timestamptz   NOT NULL,
    version             bigint        NOT NULL DEFAULT 0,
    CONSTRAINT fk_online_orders_flat FOREIGN KEY (flat_id, society_id) REFERENCES flats (id, society_id),
    CONSTRAINT uq_online_orders_provider_order UNIQUE (provider, provider_order_id),
    CONSTRAINT ck_online_orders_paid CHECK (status NOT IN ('PAID', 'REFUND_PENDING', 'REFUNDED')
        OR (paid_at IS NOT NULL AND provider_payment_id IS NOT NULL)),
    CONSTRAINT ck_online_orders_settlement CHECK (settlement = 'NONE' OR status IN ('PAID', 'REFUND_PENDING', 'REFUNDED'))
);
-- One payment settles at most one order.
CREATE UNIQUE INDEX ux_online_orders_payment ON online_payment_orders (provider, provider_payment_id)
    WHERE provider_payment_id IS NOT NULL;
-- At most one open checkout per bill / parking payment: pressing "Pay" twice reuses it (duplicate payment guard).
CREATE UNIQUE INDEX ux_online_orders_open ON online_payment_orders (purpose, target_id) WHERE status = 'CREATED';
CREATE INDEX ix_online_orders_user ON online_payment_orders (user_id, created_at DESC);
CREATE INDEX ix_online_orders_flat ON online_payment_orders (flat_id, created_at DESC);
CREATE INDEX ix_online_orders_society ON online_payment_orders (society_id, created_at DESC);
CREATE INDEX ix_online_orders_target ON online_payment_orders (purpose, target_id);
CREATE INDEX ix_online_orders_open_age ON online_payment_orders (created_at) WHERE status = 'CREATED';
CREATE INDEX ix_online_orders_open_expiry ON online_payment_orders (expires_at) WHERE status = 'CREATED';
CREATE INDEX ix_online_orders_needs_refund ON online_payment_orders (society_id) WHERE settlement = 'NEEDS_REFUND';

-- Every status change of an order (who/what verified it, failures, refunds). Immutable.
CREATE TABLE online_payment_order_events (
    id          uuid         PRIMARY KEY,
    order_id    uuid         NOT NULL REFERENCES online_payment_orders (id) ON DELETE CASCADE,
    society_id  uuid         NOT NULL REFERENCES societies (id),
    status      varchar(20)  NOT NULL,
    source      varchar(20)  NOT NULL CHECK (source IN ('APP', 'CHECKOUT', 'WEBHOOK', 'RECONCILIATION', 'OFFICE', 'SYSTEM')),
    detail      varchar(300),
    occurred_at timestamptz  NOT NULL
);
CREATE INDEX ix_online_order_events_order ON online_payment_order_events (order_id, occurred_at);
CREATE TRIGGER trg_online_payment_order_events_immutable BEFORE UPDATE ON online_payment_order_events
    FOR EACH ROW EXECUTE FUNCTION forbid_row_update();

-- Provider webhooks already handled (idempotency: providers deliver the same event more than once).
CREATE TABLE payment_webhook_events (
    id                  uuid        PRIMARY KEY,
    provider            varchar(20) NOT NULL,
    event_id            varchar(100) NOT NULL,
    event_type          varchar(60) NOT NULL,
    provider_order_id   varchar(64),
    provider_payment_id varchar(64),
    payload_sha256      varchar(64) NOT NULL,
    outcome             varchar(40) NOT NULL,
    received_at         timestamptz NOT NULL,
    CONSTRAINT uq_payment_webhook_events UNIQUE (provider, event_id)
);
CREATE INDEX ix_payment_webhook_events_received ON payment_webhook_events (received_at DESC);
