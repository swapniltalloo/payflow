package com.payments.demo.ledger.domain;

/**
 * Domain aggregate type that triggered a {@link LedgerTransaction}.
 */
public enum LedgerReferenceType {
    PAYMENT,
    REFUND
}
