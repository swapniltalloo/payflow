ALTER TABLE payments
    ADD COLUMN gateway VARCHAR(50),
    ADD COLUMN gateway_order_id VARCHAR(255);

CREATE UNIQUE INDEX uq_payments_gateway_order
    ON payments (gateway, gateway_order_id)
    WHERE gateway IS NOT NULL AND gateway_order_id IS NOT NULL;

CREATE TABLE webhook_events (
    id UUID PRIMARY KEY,
    gateway VARCHAR(50) NOT NULL,
    event_id VARCHAR(255) NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    gateway_order_id VARCHAR(255),
    payment_id UUID REFERENCES payments (id),
    payload TEXT NOT NULL,
    signature VARCHAR(255) NOT NULL,
    status VARCHAR(50) NOT NULL CHECK (status IN ('RECEIVED', 'PROCESSED', 'IGNORED', 'FAILED')),
    failure_reason VARCHAR(500),
    received_at TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ,
    CONSTRAINT uq_webhook_events_gateway_event UNIQUE (gateway, event_id)
);

CREATE INDEX idx_webhook_events_payment_id ON webhook_events (payment_id);
CREATE INDEX idx_webhook_events_gateway_order_id ON webhook_events (gateway_order_id);
