package com.payments.demo.outbox.domain;

/**
 * Delivery states for a transactional outbox event destined for Kafka.
 */
public enum OutboxEventStatus {
    PENDING,
    SENT,
    FAILED
}
