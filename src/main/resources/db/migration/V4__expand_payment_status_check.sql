ALTER TABLE payments
DROP CONSTRAINT IF EXISTS payments_status_check;

ALTER TABLE payments
    ADD CONSTRAINT payments_status_check
        CHECK (status IN (
                          'CREATED',
                          'PROCESSING',
                          'SUCCEEDED',
                          'FAILED',
                          'PARTIALLY_REFUNDED',
                          'REFUNDED'
            ));