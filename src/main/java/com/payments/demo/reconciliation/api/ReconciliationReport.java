package com.payments.demo.reconciliation.api;

import java.time.Instant;
import java.util.List;

/**
 * Summary report of double-entry ledger, payment, and refund invariant checks.
 */
public record ReconciliationReport(
        Instant checkedAt,
        int totalLedgerTransactionsChecked,
        int totalPaymentsChecked,
        boolean healthy,
        List<ReconciliationMismatch> mismatches
) {
}
