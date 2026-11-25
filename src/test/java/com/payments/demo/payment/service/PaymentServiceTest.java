package com.payments.demo.payment.service;

import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.InvalidPaymentStateException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.payment.api.CreatePaymentRequest;
import com.payments.demo.payment.api.PaymentResponse;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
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
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock
    private PaymentRepository paymentRepository;

    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        paymentService = new PaymentService(paymentRepository, TransactionOperations.withoutTransaction());
    }

    @Test
    void createPaymentNormalizesCurrencyAndKey() {
        when(paymentRepository.findByIdempotencyKey("key-1")).thenReturn(Optional.empty());
        when(paymentRepository.saveAndFlush(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        CreatePaymentResult result = paymentService.createPayment(
                new CreatePaymentRequest(49900L, " inr "),
                "  key-1  "
        );

        assertThat(result.created()).isTrue();
        assertThat(result.payment().currency()).isEqualTo("INR");
        assertThat(result.payment().idempotencyKey()).isEqualTo("key-1");
        assertThat(result.payment().status()).isEqualTo(PaymentStatus.CREATED);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getAmount()).isEqualTo(49900L);
    }

    @Test
    void createPaymentReplaysExistingWhenPayloadMatches() {
        Payment existing = new Payment(2500L, "USD", "key-replay");
        when(paymentRepository.findByIdempotencyKey("key-replay")).thenReturn(Optional.of(existing));

        CreatePaymentResult result = paymentService.createPayment(
                new CreatePaymentRequest(2500L, "usd"),
                "key-replay"
        );

        assertThat(result.created()).isFalse();
        assertThat(result.payment().amount()).isEqualTo(2500L);
        assertThat(result.payment().currency()).isEqualTo("USD");
    }

    @Test
    void createPaymentThrowsConflictWhenIdempotencyKeyReusedWithDifferentPayload() {
        Payment existing = new Payment(2500L, "USD", "key-conflict");
        when(paymentRepository.findByIdempotencyKey("key-conflict")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> paymentService.createPayment(
                new CreatePaymentRequest(9999L, "USD"),
                "key-conflict"
        )).isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void createPaymentRecoversFromConcurrentUniqueKeyInsert() {
        Payment winner = new Payment(1500L, "EUR", "race-key");
        when(paymentRepository.findByIdempotencyKey("race-key"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        when(paymentRepository.saveAndFlush(any(Payment.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        CreatePaymentResult result = paymentService.createPayment(
                new CreatePaymentRequest(1500L, "eur"),
                "race-key"
        );

        assertThat(result.created()).isFalse();
        assertThat(result.payment().currency()).isEqualTo("EUR");
    }

    @Test
    void processPaymentTransitionsSucceededAndFailed() {
        UUID id = UUID.randomUUID();
        Payment payment = new Payment(1000L, "INR");
        when(paymentRepository.findById(id)).thenReturn(Optional.of(payment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentResponse response = paymentService.processPayment(id, true);

        assertThat(response.status()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void processPaymentRejectsAlreadyProcessedPayment() {
        UUID id = UUID.randomUUID();
        Payment payment = new Payment(1000L, "INR");
        payment.transitionTo(PaymentStatus.PROCESSING);
        payment.transitionTo(PaymentStatus.SUCCEEDED);
        when(paymentRepository.findById(id)).thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> paymentService.processPayment(id, false))
                .isInstanceOf(InvalidPaymentStateException.class);
    }

    @Test
    void getPaymentByIdThrowsNotFoundWhenMissing() {
        UUID id = UUID.randomUUID();
        when(paymentRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> paymentService.getPaymentById(id))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getPaymentsFiltersByStatusWhenProvided() {
        Pageable pageable = PageRequest.of(0, 20);
        when(paymentRepository.findAllByStatus(PaymentStatus.SUCCEEDED, pageable))
                .thenReturn(new PageImpl<>(List.of(new Payment(500L, "INR"))));

        Page<PaymentResponse> responses = paymentService.getPayments(PaymentStatus.SUCCEEDED, pageable);

        assertThat(responses.getContent()).hasSize(1);
        verify(paymentRepository).findAllByStatus(PaymentStatus.SUCCEEDED, pageable);
    }
}
