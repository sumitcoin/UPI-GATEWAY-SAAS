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
