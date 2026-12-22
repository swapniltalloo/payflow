package com.payments.demo.refund.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Request body for creating a partial or full refund against a payment.
 */
public record CreateRefundRequest(
        @NotNull(message = "amount is required")
        @Positive(message = "amount must be greater than 0")
        Long amount,

        @Size(max = 255, message = "reason must be at most 255 characters")
        String reason
) {
}
