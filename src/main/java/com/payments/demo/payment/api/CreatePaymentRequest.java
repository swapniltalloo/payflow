package com.payments.demo.payment.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

/**
 * Request payload for creating a payment.
 */
public record CreatePaymentRequest(
        @NotNull(message = "amount is required")
        @Positive(message = "amount must be greater than 0")
        Long amount,

        @NotBlank(message = "currency is required")
        @Pattern(regexp = "^[A-Za-z]{3}$", message = "currency must be a 3-letter ISO code")
        String currency
) {
    public CreatePaymentRequest {
        currency = currency == null ? null : currency.trim();
    }
}
