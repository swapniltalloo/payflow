package com.payments.demo.refund.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.GatewayCallBlockedException;
import com.payments.demo.common.exception.GatewayUnavailableException;
import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.InvalidPaymentStateException;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.ledger.service.LedgerService;
import com.payments.demo.outbox.service.OutboxService;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.payment.gateway.GatewayRefundResult;
import com.payments.demo.payment.gateway.PaymentGateway;
import com.payments.demo.refund.api.CreateRefundRequest;
import com.payments.demo.refund.domain.Refund;
import com.payments.demo.refund.domain.RefundRepository;
import com.payments.demo.refund.domain.RefundStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefundServiceTest {

    private static final UUID MERCHANT_ID = UUID.randomUUID();
    private static final MerchantPrincipal PRINCIPAL =
            new MerchantPrincipal(MERCHANT_ID, "merchant@test.com", "MERCHANT");

    @Mock
    private RefundRepository refundRepository;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private PaymentGateway paymentGateway;

    @Mock
    private LedgerService ledgerService;

    @Mock
    private AuditService auditService;

    @Mock
    private OutboxService outboxService;

    private RefundService refundService;

    @BeforeEach
    void setUp() {
        refundService = new RefundService(
                refundRepository,
                paymentRepository,
                paymentGateway,
                ledgerService,
                auditService,
                outboxService,
                TransactionOperations.withoutTransaction()
        );
    }

    @Test
    void createsPartialRefundAndPostsLedgerAndOutbox() {
        UUID paymentId = UUID.randomUUID();
        UUID refundId = UUID.randomUUID();
        Payment payment = succeededPayment(paymentId, 49900L);

        when(refundRepository.findByMerchantIdAndIdempotencyKey(MERCHANT_ID, "ref-1"))
                .thenReturn(Optional.empty());
        when(paymentRepository.findByIdAndMerchantId(paymentId, MERCHANT_ID)).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(refundRepository.saveAndFlush(any(Refund.class))).thenAnswer(inv -> {
            Refund r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", refundId);
            return r;
        });
        when(refundRepository.findByIdAndMerchantId(refundId, MERCHANT_ID))
                .thenAnswer(inv -> {
                    Refund r = new Refund(paymentId, MERCHANT_ID, 15000L, "INR", "ref-1", "Item returned");
                    ReflectionTestUtils.setField(r, "id", refundId);
                    return Optional.of(r);
                });
        when(refundRepository.existsByPaymentIdAndStatusAndIdNot(paymentId, RefundStatus.PENDING, refundId))
                .thenReturn(false);
        when(refundRepository.save(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentGateway.refund(any())).thenReturn(new GatewayRefundResult("mock", "gw_ref_123"));

        CreateRefundResult result = refundService.createRefund(
                PRINCIPAL,
                paymentId,
                new CreateRefundRequest(15000L, "Item returned"),
                "ref-1"
        );

        assertThat(result.created()).isTrue();
        assertThat(result.refund().status()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(result.refund().gatewayRefundId()).isEqualTo("gw_ref_123");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(payment.getRefundedAmount()).isEqualTo(15000L);

        verify(ledgerService).recordRefundSucceeded(any(), eq(paymentId), eq(MERCHANT_ID), eq(15000L), eq("INR"));
        verify(outboxService).enqueue(eq("REFUND"), any(), eq("REFUND_SUCCEEDED"), any());
    }

    @Test
    void rejectsRefundExceedingRemainingAmountBeforeCallingGateway() {
        UUID paymentId = UUID.randomUUID();
        Payment payment = succeededPayment(paymentId, 49900L);
        payment.reserveRefund(30000L);
        payment.applyRefundCompletionStatus(false);

        when(paymentRepository.findByIdAndMerchantId(paymentId, MERCHANT_ID)).thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> refundService.createRefund(
                PRINCIPAL,
                paymentId,
                new CreateRefundRequest(25000L, "Too much"),
                null
        )).isInstanceOf(InvalidPaymentStateException.class)
                .hasMessageContaining("exceeds remaining refundable amount");

        verifyNoInteractions(paymentGateway, ledgerService);
    }

    @Test
    void replaysExistingRefundOnSameIdempotencyKeyAndThrowsConflictOnMismatch() {
        UUID paymentId = UUID.randomUUID();
        Refund existing = new Refund(paymentId, MERCHANT_ID, 10000L, "INR", "idem-ref", null);
        when(refundRepository.findByMerchantIdAndIdempotencyKey(MERCHANT_ID, "idem-ref"))
                .thenReturn(Optional.of(existing));

        CreateRefundResult replay = refundService.createRefund(
                PRINCIPAL,
                paymentId,
                new CreateRefundRequest(10000L, null),
                "idem-ref"
        );
        assertThat(replay.created()).isFalse();
        assertThat(replay.refund().amount()).isEqualTo(10000L);

        assertThatThrownBy(() -> refundService.createRefund(
                PRINCIPAL,
                paymentId,
                new CreateRefundRequest(20000L, null),
                "idem-ref"
        )).isInstanceOf(IdempotencyConflictException.class);

        verifyNoInteractions(paymentGateway, ledgerService);
    }

    @Test
    void releasesReservedAmountAndMarksRefundFailedWhenCircuitBlocksCall() {
        UUID paymentId = UUID.randomUUID();
        UUID refundId = UUID.randomUUID();
        Payment payment = succeededPayment(paymentId, 49900L);
        Refund pending = new Refund(paymentId, MERCHANT_ID, 15000L, "INR", null, null);
        ReflectionTestUtils.setField(pending, "id", refundId);

        when(paymentRepository.findByIdAndMerchantId(paymentId, MERCHANT_ID)).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(refundRepository.saveAndFlush(any(Refund.class))).thenReturn(pending);
        when(refundRepository.findByIdAndMerchantId(refundId, MERCHANT_ID)).thenReturn(Optional.of(pending));
        when(refundRepository.save(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentGateway.refund(any())).thenThrow(new GatewayCallBlockedException("Circuit open", null));

        assertThatThrownBy(() -> refundService.createRefund(
                PRINCIPAL,
                paymentId,
                new CreateRefundRequest(15000L, null),
                null
        )).isInstanceOf(GatewayUnavailableException.class);

        assertThat(payment.getRefundedAmount()).isZero();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(pending.getStatus()).isEqualTo(RefundStatus.FAILED);
        verifyNoInteractions(ledgerService);
        verify(outboxService).enqueue(eq("REFUND"), eq(refundId), eq("REFUND_FAILED"), any());
    }

    @Test
    void timeoutKeepsReservationAndReplaysPendingRefundWithoutResubmitting() {
        UUID paymentId = UUID.randomUUID();
        Payment payment = succeededPayment(paymentId, 49900L);
        CreateRefundRequest request = new CreateRefundRequest(15000L, null);
        Refund pending = new Refund(paymentId, MERCHANT_ID, 15000L, "INR", "retry", null);
        ReflectionTestUtils.setField(pending, "id", UUID.randomUUID());

        when(refundRepository.findByMerchantIdAndIdempotencyKey(MERCHANT_ID, "retry"))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(pending));
        when(paymentRepository.findByIdAndMerchantId(paymentId, MERCHANT_ID)).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(payment)).thenReturn(payment);
        when(refundRepository.saveAndFlush(any(Refund.class))).thenReturn(pending);
        when(paymentGateway.refund(any())).thenThrow(
                new GatewayUnavailableException("No response", new java.net.SocketTimeoutException()));

        CreateRefundResult first = refundService.createRefund(PRINCIPAL, paymentId, request, "retry");
        CreateRefundResult retry = refundService.createRefund(PRINCIPAL, paymentId, request, "retry");

        assertThat(first.created()).isTrue();
        assertThat(first.refund().status()).isEqualTo(RefundStatus.PENDING);
        assertThat(retry.created()).isFalse();
        assertThat(retry.refund()).isEqualTo(first.refund());
        assertThat(payment.remainingRefundableAmount()).isEqualTo(34900L);
        verify(paymentGateway).refund(any());
        verifyNoInteractions(ledgerService, outboxService);
    }

    private static Payment succeededPayment(UUID paymentId, Long amount) {
        Payment payment = new Payment(MERCHANT_ID, amount, "INR");
        ReflectionTestUtils.setField(payment, "id", paymentId);
        payment.transitionTo(PaymentStatus.PROCESSING);
        payment.assignGatewayOrder("mock", "gw_ord_123");
        payment.transitionTo(PaymentStatus.SUCCEEDED);
        return payment;
    }
}
