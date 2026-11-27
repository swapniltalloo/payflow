package com.payments.demo.payment.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.payment.api.CreatePaymentRequest;
import com.payments.demo.payment.api.PaymentResponse;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Application service orchestrating merchant-isolated payment operations and transactional audit logs.
 */
@Service
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final TransactionOperations transactionOperations;
    private final AuditService auditService;

    public PaymentService(
            PaymentRepository paymentRepository,
            TransactionOperations transactionOperations,
            AuditService auditService
    ) {
        this.paymentRepository = paymentRepository;
        this.transactionOperations = transactionOperations;
        this.auditService = auditService;
    }

    /**
     * Creates a payment for the authenticated merchant or replays an identical idempotent request.
     */
    public CreatePaymentResult createPayment(
            MerchantPrincipal principal,
            CreatePaymentRequest request,
            String idempotencyKey
    ) {
        UUID merchantId = principal.merchantId();
        String normalizedCurrency = request.currency().toUpperCase(Locale.ROOT);
        String normalizedKey = (idempotencyKey == null || idempotencyKey.isBlank())
                ? null
                : idempotencyKey.trim();

        if (normalizedKey != null) {
            Optional<Payment> existing = paymentRepository
                    .findByMerchantIdAndIdempotencyKey(merchantId, normalizedKey);
            if (existing.isPresent()) {
                return replayOrThrowConflict(existing.get(), request.amount(), normalizedCurrency);
            }
        }

        try {
            Payment saved = transactionOperations.execute(status -> {
                Payment created = paymentRepository.saveAndFlush(
                        new Payment(merchantId, request.amount(), normalizedCurrency, normalizedKey)
                );
                auditService.record(
                        merchantId,
                        principal.role(),
                        "PAYMENT_CREATED",
                        "PAYMENT",
                        created.getId(),
                        null,
                        "amount=" + created.getAmount()
                                + ",currency=" + created.getCurrency()
                                + ",status=" + created.getStatus(),
                        null
                );
                return created;
            });
            return new CreatePaymentResult(PaymentResponse.from(saved), true);
        } catch (DataIntegrityViolationException ex) {
            if (normalizedKey == null) {
                throw ex;
            }
            // Concurrent retry won the unique-key insert; inspect outside the rolled-back tx.
            Payment existing = paymentRepository
                    .findByMerchantIdAndIdempotencyKey(merchantId, normalizedKey)
                    .orElseThrow(() -> ex);
            return replayOrThrowConflict(existing, request.amount(), normalizedCurrency);
        }
    }

    @Transactional(readOnly = true)
    public Page<PaymentResponse> getPayments(
            MerchantPrincipal principal,
            PaymentStatus status,
            Pageable pageable
    ) {
        UUID merchantId = principal.merchantId();
        Page<Payment> payments = (status == null)
                ? paymentRepository.findAllByMerchantId(merchantId, pageable)
                : paymentRepository.findAllByMerchantIdAndStatus(merchantId, status, pageable);
        return payments.map(PaymentResponse::from);
    }

    @Transactional(readOnly = true)
    public PaymentResponse getPaymentById(MerchantPrincipal principal, UUID id) {
        return PaymentResponse.from(findPaymentOrThrow(principal.merchantId(), id));
    }

    @Transactional
    public PaymentResponse processPayment(
            MerchantPrincipal principal,
            UUID id,
            boolean simulateFailure
    ) {
        Payment payment = findPaymentOrThrow(principal.merchantId(), id);
        PaymentStatus previousStatus = payment.getStatus();
        payment.transitionTo(PaymentStatus.PROCESSING);
        payment.transitionTo(simulateFailure ? PaymentStatus.FAILED : PaymentStatus.SUCCEEDED);
        Payment saved = paymentRepository.save(payment);

        auditService.record(
                principal.merchantId(),
                principal.role(),
                "PAYMENT_PROCESSED",
                "PAYMENT",
                saved.getId(),
                previousStatus.name(),
                saved.getStatus().name(),
                simulateFailure ? "Simulated failure" : "Processed"
        );
        return PaymentResponse.from(saved);
    }

    private Payment findPaymentOrThrow(UUID merchantId, UUID id) {
        return paymentRepository.findByIdAndMerchantId(id, merchantId)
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
