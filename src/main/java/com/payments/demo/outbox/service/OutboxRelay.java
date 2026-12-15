package com.payments.demo.outbox.service;

import com.payments.demo.outbox.domain.OutboxEvent;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.outbox.domain.OutboxEventStatus;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Polls due {@link OutboxEvent} rows under a distributed ShedLock and publishes them to Kafka
 * with per-aggregate ordering.
 */
@Component
@ConditionalOnProperty(name = "app.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionOperations transactionOperations;
    private final String topic;
    private final int maxRetries;

    public OutboxRelay(
            OutboxEventRepository outboxEventRepository,
            KafkaTemplate<String, String> kafkaTemplate,
            TransactionOperations transactionOperations,
            @Value("${app.outbox.topic:payment.events}") String topic,
            @Value("${app.outbox.max-retries:5}") int maxRetries
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionOperations = transactionOperations;
        this.topic = topic;
        this.maxRetries = maxRetries;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:2000}")
    @SchedulerLock(
            name = "outbox_relay_publish",
            lockAtMostFor = "${app.outbox.lock-at-most-for:PT30S}",
            lockAtLeastFor = "${app.outbox.lock-at-least-for:PT0S}"
    )
    public void pollAndPublish() {
        publishPendingBatch();
    }

    public int publishPendingBatch() {
        List<OutboxEvent> dueEvents = outboxEventRepository
                .findTop50ByStatusAndNextRetryAtLessThanEqualOrderByCreatedAtAsc(
                        OutboxEventStatus.PENDING,
                        Instant.now()
                );

        int published = 0;
        for (OutboxEvent event : dueEvents) {
            try {
                // Partition key = aggregateId preserves event ordering per payment in Kafka.
                kafkaTemplate.send(topic, event.getAggregateId().toString(), event.getPayload())
                        .get(5, TimeUnit.SECONDS);

                transactionOperations.executeWithoutResult(tx -> {
                    OutboxEvent fresh = outboxEventRepository.findById(event.getId()).orElseThrow();
                    fresh.markSent(Instant.now());
                    outboxEventRepository.save(fresh);
                });
                published++;
            } catch (Exception ex) {
                log.warn("Failed to relay outbox event {} (attempt {}): {}",
                        event.getId(), event.getRetryCount() + 1, ex.getMessage());
                transactionOperations.executeWithoutResult(tx -> {
                    OutboxEvent fresh = outboxEventRepository.findById(event.getId()).orElseThrow();
                    fresh.recordFailure(ex.getMessage(), maxRetries, Instant.now());
                    outboxEventRepository.save(fresh);
                });
            }
        }
        return published;
    }
}
