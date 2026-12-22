ALTER TABLE payments
    ADD COLUMN refunded_amount BIGINT NOT NULL DEFAULT 0 CHECK (refunded_amount >= 0),
    ADD CONSTRAINT chk_payments_refunded_lte_amount CHECK (refunded_amount <= amount);

CREATE TABLE refunds (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payments (id),
    merchant_id UUID NOT NULL REFERENCES merchants (id),
    amount BIGINT NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL,
    status VARCHAR(30) NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    idempotency_key VARCHAR(255),
    gateway VARCHAR(50),
    gateway_refund_id VARCHAR(255),
    reason VARCHAR(255),
    failure_reason VARCHAR(500),
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX uq_refunds_merchant_idempotency
    ON refunds (merchant_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE INDEX idx_refunds_payment_id
    ON refunds (payment_id, created_at DESC);

CREATE INDEX idx_refunds_merchant_id
    ON refunds (merchant_id, created_at DESC);
