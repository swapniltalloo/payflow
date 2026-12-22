package com.payments.demo.reconciliation.api;

import java.util.UUID;

/**
 * Single discrepancy detected during ledger, payment, or refund reconciliation.
 */
public record ReconciliationMismatch(
        String checkType,
        UUID entityId,
        String details
) {
}
