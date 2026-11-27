git push origin mainALTER TABLE payments
    ADD COLUMN merchant_id UUID;

INSERT INTO merchants (id, name, email, password_hash, role, active, created_at, updated_at)
SELECT
    '00000000-0000-0000-0000-000000000001'::uuid,
    'Legacy System Merchant',
    'legacy-system@payflow.local',
    '$2a$10$7EqJtq98hPqEX7fNZaFWoO5rN8V/xK8R5v2M7Z4P9lM6B5J1Y2Z3W',
    'MERCHANT',
    FALSE,
    NOW(),
    NOW()
WHERE EXISTS (SELECT 1 FROM payments);

UPDATE payments
SET merchant_id = '00000000-0000-0000-0000-000000000001'::uuid
WHERE merchant_id IS NULL;

ALTER TABLE payments
    ALTER COLUMN merchant_id SET NOT NULL;

ALTER TABLE payments
    ADD CONSTRAINT fk_payments_merchant
        FOREIGN KEY (merchant_id) REFERENCES merchants (id);

ALTER TABLE payments
    DROP CONSTRAINT IF EXISTS payments_idempotency_key_key;

CREATE UNIQUE INDEX uq_payments_merchant_idempotency_key
    ON payments (merchant_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE INDEX idx_payments_merchant_status
    ON payments (merchant_id, status);
