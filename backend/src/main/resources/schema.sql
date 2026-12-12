CREATE TABLE IF NOT EXISTS sandbox_orders (
    order_id UUID PRIMARY KEY,
    client_order_id VARCHAR(64) NOT NULL UNIQUE,
    amount DECIMAL(8, 2) NOT NULL CHECK (amount >= 1 AND amount <= 100000),
    status VARCHAR(10) NOT NULL CHECK (status IN ('pending', 'paid', 'failed', 'expired')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    simulated_at TIMESTAMP WITH TIME ZONE,
    paid_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE IF NOT EXISTS gateway_webhook_outbox (
    event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES sandbox_orders(order_id),
    event_name VARCHAR(64) NOT NULL,
    payload CLOB NOT NULL,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL,
    delivered_at TIMESTAMP WITH TIME ZONE,
    attempts INTEGER NOT NULL DEFAULT 0,
    claim_token UUID,
    last_error VARCHAR(64)
);
CREATE INDEX IF NOT EXISTS gateway_webhook_due ON gateway_webhook_outbox(available_at, event_id);

CREATE TABLE IF NOT EXISTS portal_accounts (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(8) NOT NULL CHECK (role IN ('ADMIN', 'MERCHANT')),
    status VARCHAR(8) NOT NULL CHECK (status IN ('PENDING', 'ACTIVE', 'REJECTED')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS portal_reviews (
    merchant_id UUID PRIMARY KEY REFERENCES portal_accounts(id),
    actor_email VARCHAR(254) NOT NULL,
    decision VARCHAR(8) NOT NULL CHECK (decision IN ('approve', 'reject')),
    reviewed_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS portal_plans (
    id UUID PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    billing_interval VARCHAR(8) NOT NULL CHECK (billing_interval IN ('monthly', 'yearly')),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0)
);

CREATE TABLE IF NOT EXISTS portal_invoices (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL REFERENCES portal_accounts(id),
    open_slot UUID UNIQUE,
    plan_id UUID NOT NULL REFERENCES portal_plans(id),
    plan_name VARCHAR(120) NOT NULL,
    billing_interval VARCHAR(8) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    status VARCHAR(9) NOT NULL CHECK (status IN ('ISSUED', 'REVIEW', 'PAID', 'CANCELLED')),
    payment_reference VARCHAR(80) UNIQUE,
    issued_at TIMESTAMP WITH TIME ZONE NOT NULL,
    paid_at TIMESTAMP WITH TIME ZONE,
    access_until TIMESTAMP WITH TIME ZONE
);
CREATE INDEX IF NOT EXISTS portal_invoices_by_merchant ON portal_invoices (merchant_id, issued_at);

CREATE TABLE IF NOT EXISTS portal_invoice_reviews (
    id UUID PRIMARY KEY,
    invoice_id UUID NOT NULL REFERENCES portal_invoices(id),
    admin_id UUID NOT NULL REFERENCES portal_accounts(id),
    payment_reference VARCHAR(80) NOT NULL,
    decision VARCHAR(7) NOT NULL CHECK (decision IN ('approve', 'reject')),
    evidence VARCHAR(500) NOT NULL,
    verified_amount_minor BIGINT,
    reviewed_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS live_payment_accounts (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL REFERENCES portal_accounts(id),
    payee_name VARCHAR(80) NOT NULL,
    vpa VARCHAR(111) NOT NULL,
    UNIQUE (merchant_id, vpa)
);

CREATE TABLE IF NOT EXISTS live_orders (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL REFERENCES portal_accounts(id),
    account_id UUID NOT NULL REFERENCES live_payment_accounts(id),
    client_reference VARCHAR(64) NOT NULL,
    payee_name VARCHAR(80) NOT NULL,
    vpa VARCHAR(111) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor BETWEEN 100 AND 10000000),
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    status VARCHAR(7) NOT NULL CHECK (status IN ('PENDING', 'REVIEW', 'PAID')),
    utr VARCHAR(12) UNIQUE,
    paid_at TIMESTAMP WITH TIME ZONE,
    UNIQUE (merchant_id, client_reference)
);
CREATE INDEX IF NOT EXISTS live_orders_by_merchant ON live_orders (merchant_id, expires_at);
CREATE INDEX IF NOT EXISTS live_orders_review_queue ON live_orders (status, expires_at);

CREATE TABLE IF NOT EXISTS live_order_reviews (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES live_orders(id),
    admin_id UUID NOT NULL REFERENCES portal_accounts(id),
    utr VARCHAR(12) NOT NULL,
    decision VARCHAR(7) NOT NULL CHECK (decision IN ('approve', 'reject')),
    evidence VARCHAR(500) NOT NULL,
    verified_amount_minor BIGINT,
    reviewed_at TIMESTAMP WITH TIME ZONE NOT NULL
);

ALTER TABLE gateway_webhook_outbox ALTER COLUMN order_id DROP NOT NULL;
ALTER TABLE gateway_webhook_outbox ADD COLUMN IF NOT EXISTS live_order_id UUID REFERENCES live_orders(id);
ALTER TABLE gateway_webhook_outbox ADD COLUMN IF NOT EXISTS merchant_id UUID REFERENCES portal_accounts(id);
ALTER TABLE gateway_webhook_outbox ADD CONSTRAINT IF NOT EXISTS gateway_webhook_order_source CHECK (
    (order_id IS NOT NULL AND live_order_id IS NULL AND merchant_id IS NULL)
    OR (order_id IS NULL AND live_order_id IS NOT NULL AND merchant_id IS NOT NULL)
);
