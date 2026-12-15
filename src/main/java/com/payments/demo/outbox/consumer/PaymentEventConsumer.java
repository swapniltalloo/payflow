package com.payments.demo.outbox.consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

/**
 * Consumes domain events from {@code payment.events} and observes {@code payment.events.DLT}.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.consumer-enabled", havingValue = "true", matchIfMissing = true)
public class PaymentEventConsumer {

    private final ObjectMapper objectMapper;
    private final PaymentEventProcessor processor;

    public PaymentEventConsumer(ObjectMapper objectMapper, PaymentEventProcessor processor) {
        this.objectMapper = objectMapper;
        this.processor = processor;
    }

    @KafkaListener(
            topics = "${app.outbox.topic:payment.events}",
            groupId = "${app.kafka.consumer-group:payflow-event-consumer}"
    )
    public void onPaymentEvent(String payload) {
        PaymentEventEnvelope envelope;
        try {
            envelope = objectMapper.readValue(payload, PaymentEventEnvelope.class);
        } catch (Exception ex) {
            throw new InvalidEventPayloadException("Malformed payment event payload", ex);
        }
        if (envelope == null
                || envelope.aggregateId() == null
                || envelope.eventType() == null
                || envelope.eventType().isBlank()) {
            throw new InvalidEventPayloadException("Payment event missing required fields");
        }
        processor.process(envelope);
    }

    @KafkaListener(
            topics = "${app.outbox.topic:payment.events}.DLT",
            groupId = "${app.kafka.consumer-group:payflow-event-consumer}-dlt"
    )
    public void onDeadLetterEvent(ConsumerRecord<String, String> record) {
        String originalTopic = headerAsString(record, KafkaHeaders.DLT_ORIGINAL_TOPIC);
        String exceptionMessage = headerAsString(record, KafkaHeaders.DLT_EXCEPTION_MESSAGE);
        processor.recordDeadLetter(originalTopic, exceptionMessage, record.value());
    }

    private static String headerAsString(ConsumerRecord<String, String> record, String headerName) {
        Header header = record.headers().lastHeader(headerName);
        return (header == null || header.value() == null)
                ? null
                : new String(header.value(), StandardCharsets.UTF_8);
    }
}
