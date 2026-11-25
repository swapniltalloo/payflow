package com.payments.demo.payment.service;

import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.payment.api.CreatePaymentRequest;
import com.payments.demo.payment.api.PaymentResponse;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
/**
 * Application service orchestrating payment creation, idempotency, queries, and processing.
 */
@Service
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final TransactionOperations transactionOperations;

    public PaymentService(
            PaymentRepository paymentRepository,
            TransactionOperations transactionOperations
    ) {
        this.paymentRepository = paymentRepository;
        this.transactionOperations = transactionOperations;
    }

    /**
     * Creates a payment or returns the existing payment when an identical idempotency key is replayed.
     */
    public CreatePaymentResult createPayment(CreatePaymentRequest request, String idempotencyKey) {
        String normalizedCurrency = request.currency().toUpperCase(Locale.ROOT);
        String normalizedKey = (idempotencyKey == null || idempotencyKey.isBlank())
                ? null
                : idempotencyKey.trim();

        if (normalizedKey != null) {
            Optional<Payment> existing = paymentRepository.findByIdempotencyKey(normalizedKey);
            if (existing.isPresent()) {
                return replayOrThrowConflict(existing.get(), request.amount(), normalizedCurrency);
            }
        }

        try {
            Payment saved = transactionOperations.execute(status ->
                    paymentRepository.saveAndFlush(
                            new Payment(request.amount(), normalizedCurrency, normalizedKey)
                    )
            );
            return new CreatePaymentResult(PaymentResponse.from(saved), true);
        } catch (DataIntegrityViolationException ex) {
            if (normalizedKey == null) {
                throw ex;
            }
            // Concurrent retry won the unique-key insert; inspect outside the rolled-back tx.
            Payment existing = paymentRepository.findByIdempotencyKey(normalizedKey)
                    .orElseThrow(() -> ex);
            return replayOrThrowConflict(existing, request.amount(), normalizedCurrency);
        }
    }

    @Transactional(readOnly = true)
    public Page<PaymentResponse> getPayments(PaymentStatus status, Pageable pageable) {
        Page<Payment> payments = (status == null)
                ? paymentRepository.findAll(pageable)
                : paymentRepository.findAllByStatus(status, pageable);
        return payments.map(PaymentResponse::from);
    }

    @Transactional(readOnly = true)
    public PaymentResponse getPaymentById(UUID id) {
        return PaymentResponse.from(findPaymentOrThrow(id));
    }

    @Transactional
    public PaymentResponse processPayment(UUID id, boolean simulateFailure) {
        Payment payment = findPaymentOrThrow(id);
        payment.transitionTo(PaymentStatus.PROCESSING);
        payment.transitionTo(simulateFailure ? PaymentStatus.FAILED : PaymentStatus.SUCCEEDED);
        return PaymentResponse.from(paymentRepository.save(payment));
    }

    private Payment findPaymentOrThrow(UUID id) {
        return paymentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + id));
    }

    private CreatePaymentResult replayOrThrowConflict(
            Payment existing,
            Long expectedAmount,
            String expectedCurrency
    ) {
        if (!existing.getAmount().equals(expectedAmount)
                || !existing.getCurrency().equals(expectedCurrency)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key already used for a different payment"
            );
        }
        return new CreatePaymentResult(PaymentResponse.from(existing), false);
    }
}
