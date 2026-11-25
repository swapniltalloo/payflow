package com.payments.demo.payment.service;

import com.payments.demo.payment.api.PaymentResponse;

/**
 * Result of creating a payment, distinguishing new creation from idempotent replay.
 */
public record CreatePaymentResult(PaymentResponse payment, boolean created) {
}
