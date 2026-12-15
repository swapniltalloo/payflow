package com.payments.demo.outbox.consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.KafkaHeaders;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class PaymentEventConsumerTest {

    @Mock
    private PaymentEventProcessor processor;

    private PaymentEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new PaymentEventConsumer(new ObjectMapper(), processor);
    }

    @Test
    void parsesValidEnvelopeAndDelegatesToProcessor() {
        UUID paymentId = UUID.randomUUID();
        String json = """
                {
                  "aggregateType": "PAYMENT",
                  "aggregateId": "%s",
                  "eventType": "PAYMENT_CREATED",
                  "occurredAt": "2026-12-15T09:00:00Z",
                  "data": {"amount": 49900}
                }
                """.formatted(paymentId);

        consumer.onPaymentEvent(json);

        ArgumentCaptor<PaymentEventEnvelope> captor = ArgumentCaptor.forClass(PaymentEventEnvelope.class);
        verify(processor).process(captor.capture());
        assertThat(captor.getValue().aggregateId()).isEqualTo(paymentId);
        assertThat(captor.getValue().eventType()).isEqualTo("PAYMENT_CREATED");
    }

    @Test
    void throwsNonRetryableExceptionOnMalformedJsonOrMissingFields() {
        assertThatThrownBy(() -> consumer.onPaymentEvent("{bad-json"))
                .isInstanceOf(InvalidEventPayloadException.class);

        assertThatThrownBy(() -> consumer.onPaymentEvent("{\"aggregateType\":\"PAYMENT\"}"))
                .isInstanceOf(InvalidEventPayloadException.class);

        verifyNoInteractions(processor);
    }

    @Test
    void extractsDeadLetterHeadersWhenRecordingDltMessage() {
        ConsumerRecord<String, String> dltRecord =
                new ConsumerRecord<>("payment.events.DLT", 0, 0L, "key-1", "{\"bad\":true}");
        dltRecord.headers().add(KafkaHeaders.DLT_ORIGINAL_TOPIC, "payment.events".getBytes(StandardCharsets.UTF_8));
        dltRecord.headers().add(KafkaHeaders.DLT_EXCEPTION_MESSAGE, "Boom".getBytes(StandardCharsets.UTF_8));

        consumer.onDeadLetterEvent(dltRecord);

        verify(processor).recordDeadLetter("payment.events", "Boom", "{\"bad\":true}");
    }
}
