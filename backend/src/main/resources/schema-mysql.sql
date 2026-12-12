CREATE TABLE IF NOT EXISTS sandbox_orders (
    order_id CHAR(36) PRIMARY KEY,
    client_order_id VARCHAR(64) NOT NULL UNIQUE,
    amount DECIMAL(8, 2) NOT NULL CHECK (amount >= 1 AND amount <= 100000),
    status VARCHAR(10) NOT NULL CHECK (status IN ('pending', 'paid', 'failed', 'expired')),
    created_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    simulated_at TIMESTAMP(6),
    paid_at TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS portal_accounts (
    id CHAR(36) PRIMARY KEY,
    email VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(8) NOT NULL CHECK (role IN ('ADMIN', 'MERCHANT')),
    status VARCHAR(8) NOT NULL CHECK (status IN ('PENDING', 'ACTIVE', 'REJECTED')),
    created_at TIMESTAMP(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS portal_reviews (
    merchant_id CHAR(36) PRIMARY KEY,
    FOREIGN KEY (merchant_id) REFERENCES portal_accounts(id),
    actor_email VARCHAR(254) NOT NULL,
    decision VARCHAR(8) NOT NULL CHECK (decision IN ('approve', 'reject')),
    reviewed_at TIMESTAMP(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS portal_plans (
    id CHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    billing_interval VARCHAR(8) NOT NULL CHECK (billing_interval IN ('monthly', 'yearly')),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS portal_invoices (
    id CHAR(36) PRIMARY KEY,
    merchant_id CHAR(36) NOT NULL,
    FOREIGN KEY (merchant_id) REFERENCES portal_accounts(id),
    open_slot CHAR(36) UNIQUE,
    plan_id CHAR(36) NOT NULL,
    FOREIGN KEY (plan_id) REFERENCES portal_plans(id),
    plan_name VARCHAR(120) NOT NULL,
    billing_interval VARCHAR(8) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    status VARCHAR(9) NOT NULL CHECK (status IN ('ISSUED', 'REVIEW', 'PAID', 'CANCELLED')),
    payment_reference VARCHAR(80) UNIQUE,
    issued_at TIMESTAMP(6) NOT NULL,
    paid_at TIMESTAMP(6),
    access_until TIMESTAMP(6),
    INDEX portal_invoices_by_merchant (merchant_id, issued_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS portal_invoice_reviews (
    id CHAR(36) PRIMARY KEY,
    invoice_id CHAR(36) NOT NULL,
    FOREIGN KEY (invoice_id) REFERENCES portal_invoices(id),
    admin_id CHAR(36) NOT NULL,
    FOREIGN KEY (admin_id) REFERENCES portal_accounts(id),
    payment_reference VARCHAR(80) NOT NULL,
    decision VARCHAR(7) NOT NULL CHECK (decision IN ('approve', 'reject')),
    evidence VARCHAR(500) NOT NULL,
    verified_amount_minor BIGINT,
    reviewed_at TIMESTAMP(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS live_payment_accounts (
    id CHAR(36) PRIMARY KEY,
    merchant_id CHAR(36) NOT NULL,
    FOREIGN KEY (merchant_id) REFERENCES portal_accounts(id),
    payee_name VARCHAR(80) NOT NULL,
    vpa VARCHAR(111) NOT NULL,
    UNIQUE (merchant_id, vpa)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS live_orders (
    id CHAR(36) PRIMARY KEY,
    merchant_id CHAR(36) NOT NULL,
    FOREIGN KEY (merchant_id) REFERENCES portal_accounts(id),
    account_id CHAR(36) NOT NULL,
    FOREIGN KEY (account_id) REFERENCES live_payment_accounts(id),
    client_reference VARCHAR(64) NOT NULL,
    payee_name VARCHAR(80) NOT NULL,
    vpa VARCHAR(111) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor BETWEEN 100 AND 10000000),
    expires_at TIMESTAMP(6) NOT NULL,
    status VARCHAR(7) NOT NULL CHECK (status IN ('PENDING', 'REVIEW', 'PAID')),
    utr VARCHAR(12) UNIQUE,
    paid_at TIMESTAMP(6),
    UNIQUE (merchant_id, client_reference),
    INDEX live_orders_by_merchant (merchant_id, expires_at),
    INDEX live_orders_review_queue (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS live_order_reviews (
    id CHAR(36) PRIMARY KEY,
    order_id CHAR(36) NOT NULL,
    FOREIGN KEY (order_id) REFERENCES live_orders(id),
    admin_id CHAR(36) NOT NULL,
    FOREIGN KEY (admin_id) REFERENCES portal_accounts(id),
    utr VARCHAR(12) NOT NULL,
    decision VARCHAR(7) NOT NULL CHECK (decision IN ('approve', 'reject')),
    evidence VARCHAR(500) NOT NULL,
    verified_amount_minor BIGINT,
    reviewed_at TIMESTAMP(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS gateway_webhook_outbox (
    event_id CHAR(36) PRIMARY KEY,
    order_id CHAR(36),
    live_order_id CHAR(36),
    merchant_id CHAR(36),
    event_name VARCHAR(64) NOT NULL,
    payload LONGTEXT NOT NULL,
    available_at TIMESTAMP(6) NOT NULL,
    delivered_at TIMESTAMP(6),
    attempts INTEGER NOT NULL DEFAULT 0,
    claim_token CHAR(36),
    last_error VARCHAR(64),
    FOREIGN KEY (order_id) REFERENCES sandbox_orders(order_id),
    FOREIGN KEY (live_order_id) REFERENCES live_orders(id),
    FOREIGN KEY (merchant_id) REFERENCES portal_accounts(id),
    CONSTRAINT gateway_webhook_order_source CHECK (
        (order_id IS NOT NULL AND live_order_id IS NULL AND merchant_id IS NULL)
        OR (order_id IS NULL AND live_order_id IS NOT NULL AND merchant_id IS NOT NULL)
    ),
    INDEX gateway_webhook_due (available_at, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
