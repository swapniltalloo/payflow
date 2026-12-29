package com.payments.demo.payment.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.InvalidPaymentStateException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.ledger.service.LedgerService;
import com.payments.demo.outbox.service.OutboxService;
import com.payments.demo.payment.api.CreatePaymentRequest;
import com.payments.demo.payment.api.PaymentResponse;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.payment.gateway.GatewayOrderRequest;
import com.payments.demo.payment.gateway.GatewayOrderResult;
import com.payments.demo.payment.gateway.MockGatewayAdapter;
import com.payments.demo.payment.gateway.PaymentGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final UUID MERCHANT_ID = UUID.randomUUID();
    private static final MerchantPrincipal PRINCIPAL =
            new MerchantPrincipal(MERCHANT_ID, "merchant@test.com", "MERCHANT");

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private AuditService auditService;

    @Mock
    private OutboxService outboxService;

    @Mock
    private LedgerService ledgerService;

    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        paymentService = new PaymentService(
                paymentRepository,
                TransactionOperations.withoutTransaction(),
                auditService,
                new MockGatewayAdapter(),
                outboxService,
                ledgerService
        );
    }

    @Test
    void createPaymentNormalizesCurrencyKeyAndRecordsAudit() {
        when(paymentRepository.findByMerchantIdAndIdempotencyKey(MERCHANT_ID, "key-1"))
                .thenReturn(Optional.empty());
        when(paymentRepository.saveAndFlush(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        CreatePaymentResult result = paymentService.createPayment(
                PRINCIPAL,
                new CreatePaymentRequest(49900L, " inr "),
                "  key-1  "
        );

        assertThat(result.created()).isTrue();
        assertThat(result.payment().merchantId()).isEqualTo(MERCHANT_ID);
        assertThat(result.payment().currency()).isEqualTo("INR");
        assertThat(result.payment().idempotencyKey()).isEqualTo("key-1");
        assertThat(result.payment().status()).isEqualTo(PaymentStatus.CREATED);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getAmount()).isEqualTo(49900L);
        verify(auditService).record(
                eq(MERCHANT_ID),
                eq("MERCHANT"),
                eq("PAYMENT_CREATED"),
                eq("PAYMENT"),
                any(),
                eq(null),
                any(),
                eq(null)
        );
    }

    @Test
    void createPaymentReplaysExistingWhenPayloadMatches() {
        Payment existing = new Payment(MERCHANT_ID, 2500L, "USD", "key-replay");
        when(paymentRepository.findByMerchantIdAndIdempotencyKey(MERCHANT_ID, "key-replay"))
                .thenReturn(Optional.of(existing));

        CreatePaymentResult result = paymentService.createPayment(
                PRINCIPAL,
                new CreatePaymentRequest(2500L, "usd"),
                "key-replay"
        );

        assertThat(result.created()).isFalse();
        assertThat(result.payment().amount()).isEqualTo(2500L);
        assertThat(result.payment().currency()).isEqualTo("USD");
    }

    @Test
    void createPaymentThrowsConflictWhenIdempotencyKeyReusedWithDifferentPayload() {
        Payment existing = new Payment(MERCHANT_ID, 2500L, "USD", "key-conflict");
        when(paymentRepository.findByMerchantIdAndIdempotencyKey(MERCHANT_ID, "key-conflict"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> paymentService.createPayment(
                PRINCIPAL,
                new CreatePaymentRequest(9999L, "USD"),
                "key-conflict"
        )).isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void createPaymentRecoversFromConcurrentUniqueKeyInsert() {
        Payment winner = new Payment(MERCHANT_ID, 1500L, "EUR", "race-key");
        when(paymentRepository.findByMerchantIdAndIdempotencyKey(MERCHANT_ID, "race-key"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        when(paymentRepository.saveAndFlush(any(Payment.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        CreatePaymentResult result = paymentService.createPayment(
                PRINCIPAL,
                new CreatePaymentRequest(1500L, "eur"),
                "race-key"
        );

        assertThat(result.created()).isFalse();
        assertThat(result.payment().currency()).isEqualTo("EUR");
    }

    @Test
    void processPaymentTransitionsAndRecordsAudit() {
        UUID id = UUID.randomUUID();
        Payment payment = new Payment(MERCHANT_ID, 1000L, "INR");
        when(paymentRepository.findByIdAndMerchantId(id, MERCHANT_ID)).thenReturn(Optional.of(payment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentResponse response = paymentService.processPayment(PRINCIPAL, id, true);

        assertThat(response.status()).isEqualTo(PaymentStatus.FAILED);
        verifyNoInteractions(ledgerService);
        verify(auditService).record(
                eq(MERCHANT_ID),
                eq("MERCHANT"),
                eq("PAYMENT_PROCESSED"),
                eq("PAYMENT"),
                any(),
                eq("CREATED"),
                eq("FAILED"),
                eq("Simulated failure")
        );
    }

    @Test
    void processPaymentRejectsAlreadyProcessedPayment() {
        UUID id = UUID.randomUUID();
        Payment payment = new Payment(MERCHANT_ID, 1000L, "INR");
        payment.transitionTo(PaymentStatus.PROCESSING);
        payment.transitionTo(PaymentStatus.SUCCEEDED);
        when(paymentRepository.findByIdAndMerchantId(id, MERCHANT_ID)).thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> paymentService.processPayment(PRINCIPAL, id, false))
                .isInstanceOf(InvalidPaymentStateException.class);
    }

    @Test
    void getPaymentByIdThrowsNotFoundWhenMissingOrDifferentMerchant() {
        UUID id = UUID.randomUUID();
        when(paymentRepository.findByIdAndMerchantId(id, MERCHANT_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> paymentService.getPaymentById(PRINCIPAL, id))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getPaymentsFiltersByMerchantAndStatus() {
        Pageable pageable = PageRequest.of(0, 20);
        when(paymentRepository.findAllByMerchantIdAndStatus(MERCHANT_ID, PaymentStatus.SUCCEEDED, pageable))
                .thenReturn(new PageImpl<>(List.of(new Payment(MERCHANT_ID, 500L, "INR"))));

        Page<PaymentResponse> responses = paymentService.getPayments(PRINCIPAL, PaymentStatus.SUCCEEDED, pageable);

        assertThat(responses.getContent()).hasSize(1);
        verify(paymentRepository).findAllByMerchantIdAndStatus(MERCHANT_ID, PaymentStatus.SUCCEEDED, pageable);
    }

    @Test
    void initiatePaymentCallsGatewayTransitionsToProcessingAndRecordsAudit() {
        UUID id = UUID.randomUUID();
        Payment payment = new Payment(MERCHANT_ID, 49900L, "INR");
        ReflectionTestUtils.setField(payment, "id", id);
        when(paymentRepository.findByIdAndMerchantId(id, MERCHANT_ID)).thenReturn(Optional.of(payment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentResponse response = paymentService.initiatePayment(PRINCIPAL, id);

        assertThat(response.status()).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(response.gateway()).isEqualTo("mock");
        assertThat(response.gatewayOrderId()).startsWith("gw_ord_");
        verify(auditService).record(
                eq(MERCHANT_ID),
                eq("MERCHANT"),
                eq("PAYMENT_INITIATED"),
                eq("PAYMENT"),
                any(),
                eq("CREATED"),
                eq("PROCESSING"),
                any()
        );
    }

    @Test
    void initiatePaymentRejectsNonCreatedPaymentBeforeCallingGateway() {
        PaymentGateway spyGateway = mock(PaymentGateway.class);
        PaymentService serviceWithSpyGateway = new PaymentService(
                paymentRepository,
                TransactionOperations.withoutTransaction(),
                auditService,
                spyGateway,
                outboxService,
                ledgerService
        );
        UUID id = UUID.randomUUID();
        Payment payment = new Payment(MERCHANT_ID, 49900L, "INR");
        payment.transitionTo(PaymentStatus.PROCESSING);
        when(paymentRepository.findByIdAndMerchantId(id, MERCHANT_ID)).thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> serviceWithSpyGateway.initiatePayment(PRINCIPAL, id))
                .isInstanceOf(InvalidPaymentStateException.class);
        verifyNoInteractions(spyGateway);
    }
}
