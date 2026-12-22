CREATE TABLE ledger_accounts (
    id UUID PRIMARY KEY,
    account_type VARCHAR(50) NOT NULL CHECK (account_type IN ('GATEWAY_CLEARING', 'MERCHANT_PAYABLE')),
    merchant_id UUID,
    currency VARCHAR(3) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_ledger_accounts_owner CHECK (
        (account_type = 'GATEWAY_CLEARING' AND merchant_id IS NULL)
        OR (account_type = 'MERCHANT_PAYABLE' AND merchant_id IS NOT NULL)
    )
);

CREATE UNIQUE INDEX uq_ledger_accounts_gateway_clearing
    ON ledger_accounts (account_type, currency)
    WHERE merchant_id IS NULL;

CREATE UNIQUE INDEX uq_ledger_accounts_merchant_payable
    ON ledger_accounts (account_type, merchant_id, currency)
    WHERE merchant_id IS NOT NULL;

CREATE TABLE ledger_transactions (
    id UUID PRIMARY KEY,
    reference_type VARCHAR(50) NOT NULL CHECK (reference_type IN ('PAYMENT', 'REFUND')),
    reference_id UUID NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL UNIQUE,
    currency VARCHAR(3) NOT NULL,
    description VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_ledger_transactions_reference
    ON ledger_transactions (reference_type, reference_id);

CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY,
    transaction_id UUID NOT NULL REFERENCES ledger_transactions (id),
    account_id UUID NOT NULL REFERENCES ledger_accounts (id),
    entry_type VARCHAR(10) NOT NULL CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    amount BIGINT NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_ledger_entries_account
    ON ledger_entries (account_id, created_at DESC);

CREATE INDEX idx_ledger_entries_transaction
    ON ledger_entries (transaction_id);

CREATE OR REPLACE FUNCTION prevent_ledger_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'ledger tables are append-only: % on % is not allowed', TG_OP, TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_transactions_no_update_delete
    BEFORE UPDATE OR DELETE ON ledger_transactions
    FOR EACH ROW
    EXECUTE FUNCTION prevent_ledger_mutation();

CREATE TRIGGER trg_ledger_entries_no_update_delete
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW
    EXECUTE FUNCTION prevent_ledger_mutation();
