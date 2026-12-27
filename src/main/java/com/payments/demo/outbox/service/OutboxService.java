package com.payments.demo.outbox.service;

import com.payments.demo.outbox.domain.OutboxEvent;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Enqueues domain events into {@code outbox_events} inside the caller's active DB transaction.
 */
@Service
public class OutboxService {

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    public OutboxService(OutboxEventRepository outboxEventRepository, ObjectMapper objectMapper) {
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(
            String aggregateType,
            UUID aggregateId,
            String eventType,
            Map<String, Object> data
    ) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        // Delivery is at-least-once, so consumers use eventId to recognise a repeated message.
        envelope.put("eventId", UUID.randomUUID());
        envelope.put("aggregateType", aggregateType);
        envelope.put("aggregateId", aggregateId);
        envelope.put("eventType", eventType);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("data", data);

        String payload = objectMapper.writeValueAsString(envelope);
        outboxEventRepository.save(new OutboxEvent(aggregateType, aggregateId, eventType, payload));
    }

    /**
     * Gives events that exhausted their retries a fresh set of attempts.
     */
    @Transactional
    public int requeueFailed() {
        return outboxEventRepository.requeueFailed(Instant.now());
    }
}
