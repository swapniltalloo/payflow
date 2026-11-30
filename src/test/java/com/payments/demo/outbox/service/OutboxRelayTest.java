package com.payments.demo.outbox.service;

import com.payments.demo.outbox.domain.OutboxEvent;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.outbox.domain.OutboxEventStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    private OutboxRelay outboxRelay;

    @BeforeEach
    void setUp() {
        outboxRelay = new OutboxRelay(
                outboxEventRepository,
                kafkaTemplate,
                TransactionOperations.withoutTransaction(),
                "payment.events",
                3
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void publishesDueEventWithAggregateIdKeyAndMarksSent() {
        UUID paymentId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        OutboxEvent event = new OutboxEvent("PAYMENT", paymentId, "PAYMENT_CREATED", "{\"eventType\":\"PAYMENT_CREATED\"}");
        ReflectionTestUtils.setField(event, "id", eventId);

        when(outboxEventRepository.findTop50ByStatusAndNextRetryAtLessThanEqualOrderByCreatedAtAsc(
                eq(OutboxEventStatus.PENDING), any(Instant.class)))
                .thenReturn(List.of(event));
        when(outboxEventRepository.findById(eventId)).thenReturn(Optional.of(event));
        when(kafkaTemplate.send("payment.events", paymentId.toString(), event.getPayload()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        int published = outboxRelay.publishPendingBatch();

        assertThat(published).isEqualTo(1);
        assertThat(event.getStatus()).isEqualTo(OutboxEventStatus.SENT);
        assertThat(event.getSentAt()).isNotNull();
        verify(outboxEventRepository).save(event);
    }

    @Test
    void schedulesBackoffThenMarksFailedAfterMaxRetries() {
        UUID paymentId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        OutboxEvent event = new OutboxEvent("PAYMENT", paymentId, "PAYMENT_CREATED", "{}");
        ReflectionTestUtils.setField(event, "id", eventId);

        when(outboxEventRepository.findTop50ByStatusAndNextRetryAtLessThanEqualOrderByCreatedAtAsc(
                eq(OutboxEventStatus.PENDING), any(Instant.class)))
                .thenReturn(List.of(event));
        when(outboxEventRepository.findById(eventId)).thenReturn(Optional.of(event));
        when(kafkaTemplate.send("payment.events", paymentId.toString(), "{}"))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("Kafka broker down")));

        // Attempts 1 and 2 stay PENDING with incremented retryCount
        assertThat(outboxRelay.publishPendingBatch()).isZero();
        assertThat(event.getStatus()).isEqualTo(OutboxEventStatus.PENDING);
        assertThat(event.getRetryCount()).isEqualTo(1);
        assertThat(event.getLastError()).contains("Kafka broker down");

        assertThat(outboxRelay.publishPendingBatch()).isZero();
        assertThat(event.getStatus()).isEqualTo(OutboxEventStatus.PENDING);
        assertThat(event.getRetryCount()).isEqualTo(2);

        // Attempt 3 reaches maxRetries=3 -> FAILED
        assertThat(outboxRelay.publishPendingBatch()).isZero();
        assertThat(event.getStatus()).isEqualTo(OutboxEventStatus.FAILED);
        assertThat(event.getRetryCount()).isEqualTo(3);
    }
}
