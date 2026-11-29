package com.payments.demo.webhook.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

/**
 * Persistence gateway for raw {@link WebhookEvent} records.
 */
public interface WebhookEventRepository extends JpaRepository<WebhookEvent, UUID> {

    Optional<WebhookEvent> findByGatewayAndEventId(String gateway, String eventId);
}
