package com.payments.demo.common.exception;

/**
 * Thrown when an incoming gateway webhook lacks a valid HMAC signature.
 */
public class InvalidWebhookSignatureException extends RuntimeException {

    public InvalidWebhookSignatureException(String message) {
        super(message);
    }
}
