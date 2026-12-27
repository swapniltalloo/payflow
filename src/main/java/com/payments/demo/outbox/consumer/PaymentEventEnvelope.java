package com.payments.demo.outbox.consumer;

import java.util.Map;
import java.util.UUID;

/**
 * Deserialized event envelope consumed from the {@code payment.events} Kafka topic.
 */
public record PaymentEventEnvelope(
        UUID eventId,
        String aggregateType,
        UUID aggregateId,
        String eventType,
        String occurredAt,
        Map<String, Object> data
) {
}
