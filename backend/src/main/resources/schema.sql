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
