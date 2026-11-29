package com.payments.demo.webhook.api;

import com.payments.demo.webhook.domain.WebhookEventStatus;

import java.util.UUID;

/**
 * Safe acknowledgment payload returned to payment gateways after webhook processing.
 */
public record WebhookAckResponse(
        UUID webhookEventId,
        String gateway,
        String eventId,
        WebhookEventStatus status,
        boolean duplicate
) {
}
