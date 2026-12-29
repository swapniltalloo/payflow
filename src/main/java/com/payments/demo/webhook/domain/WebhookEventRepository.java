package com.payments.demo.webhook.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence gateway for raw {@link WebhookEvent} records.
 */
public interface WebhookEventRepository extends JpaRepository<WebhookEvent, UUID> {

    Optional<WebhookEvent> findByGatewayAndEventId(String gateway, String eventId);

    /**
     * Loads the event with {@code SELECT ... FOR UPDATE} so it is applied by one transaction at a time.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM WebhookEvent e WHERE e.id = :id")
    Optional<WebhookEvent> findForUpdate(@Param("id") UUID id);

    @Query("""
            SELECT e FROM WebhookEvent e
            WHERE e.status = :status AND e.receivedAt <= :receivedBefore
            ORDER BY e.lastAttemptAt ASC NULLS FIRST, e.receivedAt ASC
            """)
    List<WebhookEvent> findUnapplied(
            @Param("status") WebhookEventStatus status,
            @Param("receivedBefore") Instant receivedBefore,
            Limit limit
    );

    @Modifying
    @Query("UPDATE WebhookEvent e SET e.lastAttemptAt = :attemptedAt WHERE e.id = :id")
    void recordAttempt(@Param("id") UUID id, @Param("attemptedAt") Instant attemptedAt);

    List<WebhookEvent> findAllByPaymentId(UUID paymentId);

    long countByStatus(WebhookEventStatus status);
}
