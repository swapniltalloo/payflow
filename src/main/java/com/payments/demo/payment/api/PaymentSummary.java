package com.payments.demo.payment.api;

import com.payments.demo.payment.domain.PaymentStatus;

/**
 * Totals of one merchant's payments for one currency and status, in minor units.
 */
public record PaymentSummary(
        String currency,
        PaymentStatus status,
        long count,
        long totalAmount,
        long totalRefunded
) {
}
