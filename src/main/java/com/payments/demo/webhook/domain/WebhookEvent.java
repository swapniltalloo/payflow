package com.payments.demo.webhook.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Raw gateway webhook event stored after signature verification for idempotency and auditability.
 */
@Entity
@Table(name = "webhook_events")
public class WebhookEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 50)
    private String gateway;

    @Column(name = "event_id", nullable = false)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @Column(name = "gateway_order_id")
    private String gatewayOrderId;

    @Column(name = "payment_id")
    private UUID paymentId;

    @Column(nullable = false)
    private String payload;

    @Column(nullable = false)
    private String signature;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 50)
    private WebhookEventStatus status;

    @Column(name = "failure_reason", length = 500)
    private String failureReason;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "processed_at")
    private Instant processedAt;

    protected WebhookEvent() {
    }

    public WebhookEvent(
            String gateway,
            String eventId,
            String eventType,
            String gatewayOrderId,
            String payload,
            String signature
    ) {
        this.gateway = gateway;
        this.eventId = eventId;
        this.eventType = eventType;
        this.gatewayOrderId = gatewayOrderId;
        this.payload = payload;
        this.signature = signature;
        this.status = WebhookEventStatus.RECEIVED;
    }

    @PrePersist
    void onCreate() {
        this.receivedAt = Instant.now();
        if (this.status == null) {
            this.status = WebhookEventStatus.RECEIVED;
        }
    }

    public void markProcessed(UUID paymentId) {
        this.paymentId = paymentId;
        this.status = WebhookEventStatus.PROCESSED;
        this.failureReason = null;
        this.processedAt = Instant.now();
    }

    /**
     * Records why the event cannot be applied yet while keeping it eligible for a retry.
     */
    public void noteWaiting(String reason) {
        this.failureReason = truncateReason(reason);
    }

    public void markIgnored(UUID paymentId, String reason) {
        this.paymentId = paymentId;
        this.status = WebhookEventStatus.IGNORED;
        this.failureReason = truncateReason(reason);
        this.processedAt = Instant.now();
    }

    public void markFailed(UUID paymentId, String reason) {
        this.paymentId = paymentId;
        this.status = WebhookEventStatus.FAILED;
        this.failureReason = truncateReason(reason);
        this.processedAt = Instant.now();
    }

    private static String truncateReason(String reason) {
        if (reason == null || reason.length() <= 500) {
            return reason;
        }
        return reason.substring(0, 500);
    }

    public UUID getId() {
        return id;
    }

    public String getGateway() {
        return gateway;
    }

    public String getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getGatewayOrderId() {
        return gatewayOrderId;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public String getPayload() {
        return payload;
    }

    public String getSignature() {
        return signature;
    }

    public WebhookEventStatus getStatus() {
        return status;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }
}
