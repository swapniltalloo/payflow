package com.payments.demo.ledger.api;

import java.util.UUID;

/**
 * Currency-scoped merchant payable balance derived strictly from immutable ledger entries.
 */
public record LedgerBalanceResponse(
        UUID accountId,
        UUID merchantId,
        String currency,
        Long totalCredits,
        Long totalDebits,
        Long availableBalance
) {
}
