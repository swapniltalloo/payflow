package com.payments.demo.payment.api;

import com.payments.demo.common.validation.IsoCurrency;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * Request payload for creating a payment.
 */
public record CreatePaymentRequest(
        @NotNull(message = "amount is required")
        @Positive(message = "amount must be greater than 0")
        @Max(value = 999_999_999_999L, message = "amount is too large")
        Long amount,

        @NotBlank(message = "currency is required")
        @IsoCurrency
        String currency
) {
    public CreatePaymentRequest {
        currency = currency == null ? null : currency.trim();
    }
}
