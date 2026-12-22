package com.payments.demo.ledger.api;

import com.payments.demo.ledger.domain.LedgerEntryType;
import com.payments.demo.ledger.domain.LedgerReferenceType;

import java.time.Instant;
import java.util.UUID;

/**
 * Public API representation of an immutable double-entry ledger line for a merchant account.
 */
public record LedgerEntryResponse(
        UUID id,
        UUID transactionId,
        UUID accountId,
        LedgerEntryType entryType,
        Long amount,
        String currency,
        LedgerReferenceType referenceType,
        UUID referenceId,
        String description,
        Instant createdAt
) {
}
