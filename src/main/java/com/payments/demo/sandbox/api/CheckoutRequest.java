package com.payments.demo.sandbox.api;

import jakarta.validation.constraints.NotNull;

/**
 * The customer's choice on the mock gateway's checkout page.
 */
public record CheckoutRequest(@NotNull(message = "outcome is required") Outcome outcome) {

    public enum Outcome {
        SUCCEEDED,
        FAILED
    }
}
