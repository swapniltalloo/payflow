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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WebhookServiceTest {

    @Mock
    private WebhookEventRepository webhookEventRepository;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private AuditService auditService;

    @Mock
    private OutboxService outboxService;

    @Mock
    private LedgerService ledgerService;

    private WebhookSignatureVerifier signatureVerifier;
    private WebhookService webhookService;

    @BeforeEach
    void setUp() {
        WebhookProperties props = new WebhookProperties();
        props.setSecrets(Map.of("mock", "unit-test-secret-key-2026"));
        signatureVerifier = new WebhookSignatureVerifier(props);
        webhookService = new WebhookService(
                signatureVerifier,
                webhookEventRepository,
                paymentRepository,
                auditService,
                outboxService,
                ledgerService,
                TransactionOperations.withoutTransaction(),
                new ObjectMapper()
        );
    }

    @Test
    void processesValidSucceededWebhookAndRecordsAudit() {
        String body = "{\"eventId\":\"evt_ok_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\"gw_ord_1\"}";
        String sig = signatureVerifier.sign("mock", body);

        UUID eventId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        Payment payment = new Payment(UUID.randomUUID(), 49900L, "INR");
        ReflectionTestUtils.setField(payment, "id", paymentId);
        payment.transitionTo(PaymentStatus.PROCESSING);
        payment.assignGatewayOrder("mock", "gw_ord_1");

        WebhookEvent savedInitial = new WebhookEvent("mock", "evt_ok_1", "payment.succeeded", "gw_ord_1", body, sig);
        ReflectionTestUtils.setField(savedInitial, "id", eventId);

        when(webhookEventRepository.findByGatewayAndEventId("mock", "evt_ok_1")).thenReturn(Optional.empty());
        when(webhookEventRepository.saveAndFlush(any(WebhookEvent.class))).thenReturn(savedInitial);
        when(webhookEventRepository.findForUpdate(eventId)).thenReturn(Optional.of(savedInitial));
        when(paymentRepository.findByGatewayAndGatewayOrderId("mock", "gw_ord_1")).thenReturn(Optional.of(payment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(webhookEventRepository.save(any(WebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        WebhookAckResponse ack = webhookService.handleWebhook("mock", sig, body);

        assertThat(ack.duplicate()).isFalse();
        assertThat(ack.status()).isEqualTo(WebhookEventStatus.PROCESSED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        verify(ledgerService).recordPaymentSucceeded(paymentId, payment.getMerchantId(), 49900L, "INR");
        verify(auditService).record(
                isNull(),
                eq("GATEWAY"),
                eq("PAYMENT_WEBHOOK_SUCCEEDED"),
                eq("PAYMENT"),
                eq(paymentId),
                eq("PROCESSING"),
                eq("SUCCEEDED"),
                any()
        );
    }

    @Test
    void deduplicatesAlreadyStoredWebhookEvent() {
        String body = "{\"eventId\":\"evt_dup_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\"gw_ord_1\"}";
        String sig = signatureVerifier.sign("mock", body);
        WebhookEvent existing = new WebhookEvent("mock", "evt_dup_1", "payment.succeeded", "gw_ord_1", body, sig);
        UUID existingId = UUID.randomUUID();
        ReflectionTestUtils.setField(existing, "id", existingId);
        existing.markProcessed(UUID.randomUUID());

        when(webhookEventRepository.findByGatewayAndEventId("mock", "evt_dup_1"))
                .thenReturn(Optional.of(existing));

        WebhookAckResponse ack = webhookService.handleWebhook("mock", sig, body);

        assertThat(ack.duplicate()).isTrue();
        assertThat(ack.webhookEventId()).isEqualTo(existingId);
        assertThat(ack.status()).isEqualTo(WebhookEventStatus.PROCESSED);
        verifyNoInteractions(paymentRepository, auditService);
    }

    @Test
    void recoversFromConcurrentDuplicateInsert() {
        String body = "{\"eventId\":\"evt_race\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\"gw_ord_1\"}";
        String sig = signatureVerifier.sign("mock", body);
        WebhookEvent winner = new WebhookEvent("mock", "evt_race", "payment.succeeded", "gw_ord_1", body, sig);
        ReflectionTestUtils.setField(winner, "id", UUID.randomUUID());
        winner.markProcessed(UUID.randomUUID());

        when(webhookEventRepository.findByGatewayAndEventId("mock", "evt_race"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        when(webhookEventRepository.saveAndFlush(any(WebhookEvent.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate"));

        WebhookAckResponse ack = webhookService.handleWebhook("mock", sig, body);

        assertThat(ack.duplicate()).isTrue();
        assertThat(ack.status()).isEqualTo(WebhookEventStatus.PROCESSED);
        verifyNoInteractions(paymentRepository, auditService);
    }

    @Test
    void marksUnsupportedEventTypeAsIgnored() {
        String body = "{\"eventId\":\"evt_ign\",\"eventType\":\"order.created\",\"gatewayOrderId\":\"gw_ord_1\"}";
        String sig = signatureVerifier.sign("mock", body);
        UUID eventId = UUID.randomUUID();
        WebhookEvent savedInitial = new WebhookEvent("mock", "evt_ign", "order.created", "gw_ord_1", body, sig);
        ReflectionTestUtils.setField(savedInitial, "id", eventId);

        when(webhookEventRepository.findByGatewayAndEventId("mock", "evt_ign")).thenReturn(Optional.empty());
        when(webhookEventRepository.saveAndFlush(any(WebhookEvent.class))).thenReturn(savedInitial);
        when(webhookEventRepository.findForUpdate(eventId)).thenReturn(Optional.of(savedInitial));
        when(webhookEventRepository.save(any(WebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        WebhookAckResponse ack = webhookService.handleWebhook("mock", sig, body);

        assertThat(ack.duplicate()).isFalse();
        assertThat(ack.status()).isEqualTo(WebhookEventStatus.IGNORED);
        verifyNoInteractions(paymentRepository, auditService);
    }

    @Test
    void marksEventFailedWhenPaymentTransitionIsIllegal() {
        String body = "{\"eventId\":\"evt_bad_state\",\"eventType\":\"payment.failed\",\"gatewayOrderId\":\"gw_ord_done\"}";
        String sig = signatureVerifier.sign("mock", body);

        UUID eventId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        Payment alreadySucceeded = new Payment(UUID.randomUUID(), 49900L, "INR");
        ReflectionTestUtils.setField(alreadySucceeded, "id", paymentId);
        alreadySucceeded.transitionTo(PaymentStatus.PROCESSING);
        alreadySucceeded.transitionTo(PaymentStatus.SUCCEEDED);
        alreadySucceeded.assignGatewayOrder("mock", "gw_ord_done");

        WebhookEvent savedInitial = new WebhookEvent("mock", "evt_bad_state", "payment.failed", "gw_ord_done", body, sig);
        ReflectionTestUtils.setField(savedInitial, "id", eventId);

        when(webhookEventRepository.findByGatewayAndEventId("mock", "evt_bad_state")).thenReturn(Optional.empty());
        when(webhookEventRepository.saveAndFlush(any(WebhookEvent.class))).thenReturn(savedInitial);
        when(webhookEventRepository.findForUpdate(eventId)).thenReturn(Optional.of(savedInitial));
        when(paymentRepository.findByGatewayAndGatewayOrderId("mock", "gw_ord_done"))
                .thenReturn(Optional.of(alreadySucceeded));
        when(webhookEventRepository.save(any(WebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        WebhookAckResponse ack = webhookService.handleWebhook("mock", sig, body);

        assertThat(ack.status()).isEqualTo(WebhookEventStatus.FAILED);
        assertThat(alreadySucceeded.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        verify(paymentRepository, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void rejectsMalformedJsonPayloadAfterSignatureCheck() {
        String body = "{not-valid-json";
        String sig = signatureVerifier.sign("mock", body);

        assertThatThrownBy(() -> webhookService.handleWebhook("mock", sig, body))
                .isInstanceOf(InvalidWebhookPayloadException.class);
        verifyNoInteractions(webhookEventRepository, paymentRepository, auditService);
    }
}
