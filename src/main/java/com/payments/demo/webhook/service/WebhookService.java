package com.payments.demo.webhook.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.InvalidPaymentStateException;
import com.payments.demo.common.exception.InvalidWebhookPayloadException;
import com.payments.demo.ledger.service.LedgerService;
import com.payments.demo.outbox.service.OutboxService;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.webhook.api.WebhookAckResponse;
import com.payments.demo.webhook.domain.WebhookEvent;
import com.payments.demo.webhook.domain.WebhookEventRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Verifies raw webhook signatures, stores immutable raw events, deduplicates deliveries,
 * and drives payment state transitions with transactional audit logging.
 */
@Service
public class WebhookService {

    private final WebhookSignatureVerifier signatureVerifier;
    private final WebhookEventRepository webhookEventRepository;
    private final PaymentRepository paymentRepository;
    private final AuditService auditService;
    private final OutboxService outboxService;
    private final LedgerService ledgerService;
    private final TransactionOperations transactionOperations;
    private final ObjectMapper objectMapper;

    public WebhookService(
            WebhookSignatureVerifier signatureVerifier,
            WebhookEventRepository webhookEventRepository,
            PaymentRepository paymentRepository,
            AuditService auditService,
            OutboxService outboxService,
            LedgerService ledgerService,
            TransactionOperations transactionOperations,
            ObjectMapper objectMapper
    ) {
        this.signatureVerifier = signatureVerifier;
        this.webhookEventRepository = webhookEventRepository;
        this.paymentRepository = paymentRepository;
        this.auditService = auditService;
        this.outboxService = outboxService;
        this.ledgerService = ledgerService;
        this.transactionOperations = transactionOperations;
        this.objectMapper = objectMapper;
    }

    public WebhookAckResponse handleWebhook(String gateway, String signatureHeader, String rawBody) {
        String normalizedGateway = gateway == null ? "" : gateway.trim().toLowerCase(Locale.ROOT);
        signatureVerifier.verifyOrThrow(normalizedGateway, rawBody, signatureHeader);

        ParsedWebhook parsed = parsePayload(rawBody);

        Optional<WebhookEvent> existing = webhookEventRepository
                .findByGatewayAndEventId(normalizedGateway, parsed.eventId());
        if (existing.isPresent()) {
            WebhookEvent found = existing.get();
            return new WebhookAckResponse(
                    found.getId(),
                    found.getGateway(),
                    found.getEventId(),
                    found.getStatus(),
                    true
            );
        }

        WebhookEvent storedEvent;
        try {
            storedEvent = transactionOperations.execute(status -> webhookEventRepository.saveAndFlush(
                    new WebhookEvent(
                            normalizedGateway,
                            parsed.eventId(),
                            parsed.eventType(),
                            parsed.gatewayOrderId(),
                            rawBody,
                            signatureHeader.trim()
                    )
            ));
        } catch (DataIntegrityViolationException ex) {
            WebhookEvent winner = webhookEventRepository
                    .findByGatewayAndEventId(normalizedGateway, parsed.eventId())
                    .orElseThrow(() -> ex);
            return new WebhookAckResponse(
                    winner.getId(),
                    winner.getGateway(),
                    winner.getEventId(),
                    winner.getStatus(),
                    true
            );
        }

        WebhookEvent finalEvent = applyEvent(storedEvent.getId(), parsed);
        return new WebhookAckResponse(
                finalEvent.getId(),
                finalEvent.getGateway(),
                finalEvent.getEventId(),
                finalEvent.getStatus(),
                false
        );
    }

    private WebhookEvent applyEvent(UUID webhookEventId, ParsedWebhook parsed) {
        PaymentStatus targetStatus = mapEventType(parsed.eventType());
        if (targetStatus == null) {
            return updateEventOutcome(webhookEventId, null, true, "Ignored event type: " + parsed.eventType());
        }
        if (parsed.gatewayOrderId() == null) {
            return updateEventOutcome(webhookEventId, null, false, "Missing gatewayOrderId in webhook payload");
        }

        AtomicReference<UUID> matchedPaymentId = new AtomicReference<>();
        try {
            return transactionOperations.execute(tx -> {
                WebhookEvent event = webhookEventRepository.findById(webhookEventId).orElseThrow();
                Optional<Payment> paymentOpt = paymentRepository
                        .findByGatewayAndGatewayOrderId(event.getGateway(), parsed.gatewayOrderId());
                if (paymentOpt.isEmpty()) {
                    event.markFailed(null, "Payment not found for gatewayOrderId: " + parsed.gatewayOrderId());
                    return webhookEventRepository.save(event);
                }

                Payment payment = paymentOpt.get();
                matchedPaymentId.set(payment.getId());
                PaymentStatus previousStatus = payment.getStatus();
                payment.transitionTo(targetStatus);
                Payment savedPayment = paymentRepository.save(payment);

                if (savedPayment.getStatus() == PaymentStatus.SUCCEEDED) {
                    ledgerService.recordPaymentSucceeded(
                            savedPayment.getId(),
                            savedPayment.getMerchantId(),
                            savedPayment.getAmount(),
                            savedPayment.getCurrency()
                    );
                }

                auditService.record(
                        null,
                        "GATEWAY",
                        "PAYMENT_WEBHOOK_" + targetStatus.name(),
                        "PAYMENT",
                        savedPayment.getId(),
                        previousStatus.name(),
                        savedPayment.getStatus().name(),
                        "gateway=" + event.getGateway() + ",eventId=" + event.getEventId()
                );
                Map<String, Object> webhookData = new LinkedHashMap<>();
                webhookData.put("paymentId", savedPayment.getId());
                webhookData.put("merchantId", savedPayment.getMerchantId());
                webhookData.put("gateway", event.getGateway());
                webhookData.put("gatewayOrderId", savedPayment.getGatewayOrderId());
                webhookData.put("status", savedPayment.getStatus().name());
                outboxService.enqueue(
                        "PAYMENT",
                        savedPayment.getId(),
                        "PAYMENT_" + savedPayment.getStatus().name(),
                        webhookData
                );

                event.markProcessed(savedPayment.getId());
                return webhookEventRepository.save(event);
            });
        } catch (InvalidPaymentStateException ex) {
            return updateEventOutcome(webhookEventId, matchedPaymentId.get(), false, ex.getMessage());
        }
    }

    private WebhookEvent updateEventOutcome(UUID webhookEventId, UUID paymentId, boolean ignored, String reason) {
        return transactionOperations.execute(tx -> {
            WebhookEvent event = webhookEventRepository.findById(webhookEventId).orElseThrow();
            if (ignored) {
                event.markIgnored(paymentId, reason);
            } else {
                event.markFailed(paymentId, reason);
            }
            return webhookEventRepository.save(event);
        });
    }

    private static PaymentStatus mapEventType(String eventType) {
        return switch (eventType.toLowerCase(Locale.ROOT)) {
            case "payment.succeeded" -> PaymentStatus.SUCCEEDED;
            case "payment.failed" -> PaymentStatus.FAILED;
            default -> null;
        };
    }

    private ParsedWebhook parsePayload(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw new InvalidWebhookPayloadException("Webhook body must not be empty");
        }
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            String eventId = requiredText(root, "eventId");
            String eventType = requiredText(root, "eventType");
            String gatewayOrderId = optionalText(root, "gatewayOrderId");
            return new ParsedWebhook(eventId, eventType, gatewayOrderId);
        } catch (JacksonException ex) {
            throw new InvalidWebhookPayloadException("Malformed webhook JSON payload");
        }
    }

    private static String requiredText(JsonNode root, String field) {
        String value = optionalText(root, field);
        if (value == null) {
            throw new InvalidWebhookPayloadException("Missing required webhook field: " + field);
        }
        return value;
    }

    private static String optionalText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isString()) {
            return null;
        }
        String trimmed = node.asString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record ParsedWebhook(String eventId, String eventType, String gatewayOrderId) {
    }
}
