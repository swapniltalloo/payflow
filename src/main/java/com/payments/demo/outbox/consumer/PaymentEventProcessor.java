package com.payments.demo.outbox.consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Handles validated payment domain events and records dead-letter observations.
 */
@Service
public class PaymentEventProcessor {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventProcessor.class);

    public void process(PaymentEventEnvelope envelope) {
        log.info("Processed Kafka payment event: eventId={}, eventType={}, aggregateId={}, occurredAt={}",
                envelope.eventId(), envelope.eventType(), envelope.aggregateId(), envelope.occurredAt());
    }

    public void recordDeadLetter(String originalTopic, String exceptionMessage, String payload) {
        log.error("Dead-lettered event from topic={}: reason={}, payload={}",
                originalTopic, exceptionMessage, payload);
    }
}
