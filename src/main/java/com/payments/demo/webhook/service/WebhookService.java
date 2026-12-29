package com.payments.demo.webhook.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.InvalidWebhookPayloadException;
import com.payments.demo.ledger.service.LedgerService;
import com.payments.demo.outbox.service.OutboxService;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.webhook.api.WebhookAckResponse;
import com.payments.demo.webhook.domain.WebhookEvent;
import com.payments.demo.webhook.domain.WebhookEventRepository;
import com.payments.demo.webhook.domain.WebhookEventStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Verifies raw webhook signatures, stores immutable raw events, deduplicates deliveries,
 * and drives payment state transitions with transactional audit logging.
 */
@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);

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
        boolean duplicate = existing.isPresent();
        WebhookEvent event;
        if (duplicate) {
            event = existing.get();
        } else {
            try {
                event = transactionOperations.execute(status -> webhookEventRepository.saveAndFlush(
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
                event = webhookEventRepository
                        .findByGatewayAndEventId(normalizedGateway, parsed.eventId())
                        .orElseThrow(() -> ex);
                duplicate = true;
            }
        }

        // RECEIVED means "stored but not applied yet", so a redelivery must finish the work.
        if (event.getStatus() == WebhookEventStatus.RECEIVED) {
            event = applyEvent(event.getId(), parsed);
        }
        return new WebhookAckResponse(
                event.getId(),
                event.getGateway(),
                event.getEventId(),
                event.getStatus(),
                duplicate
        );
    }

    /**
     * Retries stored events that were never applied because of a crash, a lock conflict, or because
     * they arrived before the payment's gateway order was saved. Events that still match no payment
     * after {@code giveUpBefore} are marked FAILED.
     *
     * @return number of events that reached a final state
     */
    public int recoverUnappliedEvents(Instant receivedBefore, Instant giveUpBefore, int batchSize) {
        int resolved = 0;
        for (WebhookEvent event : webhookEventRepository.findUnapplied(
                WebhookEventStatus.RECEIVED, receivedBefore, Limit.of(batchSize))) {
            transactionOperations.executeWithoutResult(status ->
                    webhookEventRepository.recordAttempt(event.getId(), Instant.now()));
            try {
                WebhookEvent result = applyEvent(event.getId(), parsePayload(event.getPayload()));
                if (result.getStatus() == WebhookEventStatus.RECEIVED
                        && event.getReceivedAt().isBefore(giveUpBefore)) {
                    result = giveUp(event.getId());
                }
                resolved += result.getStatus() == WebhookEventStatus.RECEIVED ? 0 : 1;
            } catch (RuntimeException ex) {
                log.warn("Webhook event {} could not be applied yet: {}", event.getId(), ex.getMessage());
            }
        }
        return resolved;
    }

    /**
     * Applies one stored event in a single transaction. The row lock makes parallel deliveries of the
     * same event wait, and the status check makes the later ones a no-op.
     */
    private WebhookEvent applyEvent(UUID webhookEventId, ParsedWebhook parsed) {
        return transactionOperations.execute(tx -> {
            WebhookEvent event = webhookEventRepository.findForUpdate(webhookEventId).orElseThrow();
            if (event.getStatus() != WebhookEventStatus.RECEIVED) {
                return event;
            }

            PaymentStatus targetStatus = mapEventType(parsed.eventType());
            if (targetStatus == null) {
                event.markIgnored(null, "Ignored event type: " + parsed.eventType());
                return webhookEventRepository.save(event);
            }
            if (parsed.gatewayOrderId() == null) {
                event.markFailed(null, "Missing gatewayOrderId in webhook payload");
                return webhookEventRepository.save(event);
            }

            Optional<Payment> match = paymentRepository
                    .findByGatewayAndGatewayOrderId(event.getGateway(), parsed.gatewayOrderId());
            if (match.isEmpty()) {
                // The gateway can call back before initiatePayment commits. Stay RECEIVED and retry later.
                event.noteWaiting("Payment not found for gatewayOrderId: " + parsed.gatewayOrderId());
                return webhookEventRepository.save(event);
            }

            Payment payment = match.get();
            Optional<String> rejection = rejectionReason(payment, targetStatus, parsed);
            if (rejection.isPresent()) {
                log.error("Webhook event {} rejected for payment {}: {}",
                        event.getId(), payment.getId(), rejection.get());
                event.markFailed(payment.getId(), rejection.get());
                return webhookEventRepository.save(event);
            }

            settlePayment(event, payment, targetStatus);
            event.markProcessed(payment.getId());
            return webhookEventRepository.save(event);
        });
    }

    private void settlePayment(WebhookEvent event, Payment payment, PaymentStatus targetStatus) {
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
        webhookData.put("amount", savedPayment.getAmount());
        webhookData.put("currency", savedPayment.getCurrency());
        webhookData.put("status", savedPayment.getStatus().name());
        outboxService.enqueue(
                "PAYMENT",
                savedPayment.getId(),
                "PAYMENT_" + savedPayment.getStatus().name(),
                webhookData
        );
    }

    private WebhookEvent giveUp(UUID webhookEventId) {
        return transactionOperations.execute(tx -> {
            WebhookEvent event = webhookEventRepository.findForUpdate(webhookEventId).orElseThrow();
            if (event.getStatus() == WebhookEventStatus.RECEIVED) {
                log.error("Giving up on webhook event {}: {}", event.getId(), event.getFailureReason());
                event.markFailed(null, event.getFailureReason());
            }
            return webhookEventRepository.save(event);
        });
    }

    /**
     * A valid signature proves who sent the event, not that it fits this payment.
     */
    private static Optional<String> rejectionReason(Payment payment, PaymentStatus target, ParsedWebhook parsed) {
        if (parsed.amount() != null && !parsed.amount().equals(payment.getAmount())) {
            return Optional.of("Amount mismatch: expected " + payment.getAmount() + " but got " + parsed.amount());
        }
        if (parsed.currency() != null && !parsed.currency().equalsIgnoreCase(payment.getCurrency())) {
            return Optional.of("Currency mismatch: expected " + payment.getCurrency() + " but got " + parsed.currency());
        }
        if (!payment.getStatus().canTransitionTo(target)) {
            return Optional.of("Cannot transition payment from " + payment.getStatus() + " to " + target);
        }
        return Optional.empty();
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
            String eventId = requireMaxLength("eventId", requiredText(root, "eventId"), 255);
            String eventType = requireMaxLength("eventType", requiredText(root, "eventType"), 100);
            String gatewayOrderId = requireMaxLength("gatewayOrderId", optionalText(root, "gatewayOrderId"), 255);
            return new ParsedWebhook(eventId, eventType, gatewayOrderId, optionalAmount(root), optionalText(root, "currency"));
        } catch (JacksonException ex) {
            throw new InvalidWebhookPayloadException("Malformed webhook JSON payload");
        }
    }

    private static Long optionalAmount(JsonNode root) {
        JsonNode node = root.get("amount");
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new InvalidWebhookPayloadException("Webhook amount must be an integer in minor units");
        }
        return node.asLong();
    }

    private static String requireMaxLength(String field, String value, int maxLength) {
        if (value != null && value.length() > maxLength) {
            throw new InvalidWebhookPayloadException("Webhook field too long: " + field);
        }
        return value;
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

    private record ParsedWebhook(
            String eventId,
            String eventType,
            String gatewayOrderId,
            Long amount,
            String currency
    ) {
    }
}
