package com.payments.demo;

public record CreatePaymentRequest(Long amount, String currency) {
}
