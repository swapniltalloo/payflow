-- Background recovery picks the least recently attempted rows first, so one stuck row cannot starve the rest.
ALTER TABLE webhook_events ADD COLUMN last_attempt_at TIMESTAMPTZ;
ALTER TABLE refunds ADD COLUMN last_attempt_at TIMESTAMPTZ;

CREATE INDEX idx_webhook_events_unapplied
    ON webhook_events (last_attempt_at NULLS FIRST, received_at)
    WHERE status = 'RECEIVED';

CREATE INDEX idx_refunds_pending
    ON refunds (last_attempt_at NULLS FIRST, created_at)
    WHERE status = 'PENDING';

-- Used by the relay to keep events of one aggregate in order.
CREATE INDEX idx_outbox_events_pending_aggregate
    ON outbox_events (aggregate_id, created_at)
    WHERE status = 'PENDING';

-- Row-level triggers do not fire for TRUNCATE, so append-only tables need a statement-level guard as well.
CREATE TRIGGER trg_audit_logs_no_truncate
    BEFORE TRUNCATE ON audit_logs
    FOR EACH STATEMENT
    EXECUTE FUNCTION prevent_audit_log_mutation();

CREATE TRIGGER trg_ledger_transactions_no_truncate
    BEFORE TRUNCATE ON ledger_transactions
    FOR EACH STATEMENT
    EXECUTE FUNCTION prevent_ledger_mutation();

CREATE TRIGGER trg_ledger_entries_no_truncate
    BEFORE TRUNCATE ON ledger_entries
    FOR EACH STATEMENT
    EXECUTE FUNCTION prevent_ledger_mutation();
