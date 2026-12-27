package com.payments.demo.outbox.domain;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Queries due outbox events for relay and inspects events per aggregate.
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Due PENDING events, oldest first. An event is held back while an older event of the same aggregate
     * is waiting for its retry, otherwise consumers could see PAYMENT_SUCCEEDED before PAYMENT_CREATED.
     */
    @Query("""
            SELECT e FROM OutboxEvent e
            WHERE e.status = com.payments.demo.outbox.domain.OutboxEventStatus.PENDING
              AND e.nextRetryAt <= :now
              AND NOT EXISTS (
                  SELECT 1 FROM OutboxEvent earlier
                  WHERE earlier.aggregateId = e.aggregateId
                    AND earlier.status = com.payments.demo.outbox.domain.OutboxEventStatus.PENDING
                    AND earlier.createdAt < e.createdAt
                    AND earlier.nextRetryAt > :now
              )
            ORDER BY e.createdAt ASC
            """)
    List<OutboxEvent> findPublishable(@Param("now") Instant now, Limit limit);

    /**
     * Puts FAILED events back in the queue after an operator has fixed the cause.
     */
    @Modifying
    @Query("""
            UPDATE OutboxEvent e
            SET e.status = com.payments.demo.outbox.domain.OutboxEventStatus.PENDING,
                e.retryCount = 0, e.nextRetryAt = :now
            WHERE e.status = com.payments.demo.outbox.domain.OutboxEventStatus.FAILED
            """)
    int requeueFailed(@Param("now") Instant now);

    List<OutboxEvent> findAllByAggregateIdIn(Collection<UUID> aggregateIds);

    long countByStatus(OutboxEventStatus status);

    List<OutboxEvent> findAllByAggregateIdOrderByCreatedAtAsc(UUID aggregateId);
}
