package com.payments.demo.outbox.consumer;

/**
 * Thrown when a consumed Kafka message cannot be parsed or lacks required envelope fields.
 */
public class InvalidEventPayloadException extends RuntimeException {

    public InvalidEventPayloadException(String message) {
        super(message);
    }

    public InvalidEventPayloadException(String message, Throwable cause) {
        super(message, cause);
    }
}
