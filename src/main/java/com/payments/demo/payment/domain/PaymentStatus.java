package com.payments.demo.payment.domain;

/**
 * Allowed lifecycle states for a payment and valid state-machine transitions.
 */
public enum PaymentStatus {
    CREATED,
    PROCESSING,
    SUCCEEDED,
    FAILED,
    PARTIALLY_REFUNDED,
    REFUNDED;

    public boolean canTransitionTo(PaymentStatus target) {
        return switch (this) {
            case CREATED -> target == PROCESSING;
            case PROCESSING -> target == SUCCEEDED || target == FAILED;
            case SUCCEEDED -> target == PARTIALLY_REFUNDED || target == REFUNDED;
            case PARTIALLY_REFUNDED -> target == PARTIALLY_REFUNDED || target == REFUNDED;
            case FAILED, REFUNDED -> false;
        };
    }
}