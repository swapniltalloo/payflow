ALTER TABLE payments
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

CREATE INDEX idx_payments_status ON payments (status);
