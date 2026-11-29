package com.payments.demo.common.exception;

/**
 * Thrown when a verified webhook payload is malformed or missing required fields.
 */
public class InvalidWebhookPayloadException extends RuntimeException {

    public InvalidWebhookPayloadException(String message) {
        super(message);
    }
}
