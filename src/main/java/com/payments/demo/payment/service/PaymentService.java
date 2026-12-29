package com.payments.demo.payment.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.InvalidPaymentStateException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.common.validation.IdempotencyKeys;
import com.payments.demo.ledger.service.LedgerService;
import com.payments.demo.outbox.service.OutboxService;
import com.payments.demo.payment.api.CreatePaymentRequest;
import com.payments.demo.payment.api.PaymentResponse;
import com.payments.demo.payment.api.PaymentSummary;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.payment.gateway.GatewayOrderRequest;
import com.payments.demo.payment.gateway.GatewayOrderResult;
import com.payments.demo.payment.gateway.PaymentGateway;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private final PaymentGateway paymentGateway;
    private final OutboxService outboxService;
    private final LedgerService ledgerService;

    public PaymentService(
            PaymentRepository paymentRepository,
            TransactionOperations transactionOperations,
            AuditService auditService,
            PaymentGateway paymentGateway,
            OutboxService outboxService,
            LedgerService ledgerService
    ) {
        this.paymentRepository = paymentRepository;
        this.transactionOperations = transactionOperations;
        this.auditService = auditService;
        this.paymentGateway = paymentGateway;
        this.outboxService = outboxService;
        this.ledgerService = ledgerService;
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
        String normalizedKey = IdempotencyKeys.normalize(idempotencyKey);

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
                Map<String, Object> createdData = new LinkedHashMap<>();
                createdData.put("paymentId", created.getId());
                createdData.put("merchantId", merchantId);
                createdData.put("amount", created.getAmount());
                createdData.put("currency", created.getCurrency());
                createdData.put("status", created.getStatus().name());
                outboxService.enqueue(
                        "PAYMENT",
                        created.getId(),
                        "PAYMENT_CREATED",
                        createdData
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
    public List<PaymentSummary> getSummary(MerchantPrincipal principal) {
        return paymentRepository.summarize(principal.merchantId());
    }

    @Transactional(readOnly = true)
    public PaymentResponse getPaymentById(MerchantPrincipal principal, UUID id) {
        return PaymentResponse.from(findPaymentOrThrow(principal.merchantId(), id));
    }

    /**
     * Creates an order at the external payment gateway outside any DB transaction, then marks the
     * payment {@code PROCESSING} and records an audit entry atomically.
     */
    public PaymentResponse initiatePayment(MerchantPrincipal principal, UUID id) {
        UUID merchantId = principal.merchantId();
        Payment initial = findPaymentOrThrow(merchantId, id);
        if (!initial.getStatus().canTransitionTo(PaymentStatus.PROCESSING)) {
            throw new InvalidPaymentStateException(
                    "Cannot transition payment from " + initial.getStatus() + " to " + PaymentStatus.PROCESSING
            );
        }

        // External gateway calls must run outside any database transaction to avoid holding locks.
        GatewayOrderResult order = paymentGateway.createOrder(
                new GatewayOrderRequest(initial.getId(), initial.getAmount(), initial.getCurrency())
        );

        Payment updated = transactionOperations.execute(status -> {
            Payment payment = findPaymentOrThrow(merchantId, id);
            PaymentStatus previousStatus = payment.getStatus();
            payment.transitionTo(PaymentStatus.PROCESSING);
            payment.assignGatewayOrder(order.gateway(), order.gatewayOrderId());
            Payment saved = paymentRepository.save(payment);

            auditService.record(
                    merchantId,
                    principal.role(),
                    "PAYMENT_INITIATED",
                    "PAYMENT",
                    saved.getId(),
                    previousStatus.name(),
                    saved.getStatus().name(),
                    "gateway=" + order.gateway() + ",gatewayOrderId=" + order.gatewayOrderId()
            );
            Map<String, Object> initiatedData = new LinkedHashMap<>();
            initiatedData.put("paymentId", saved.getId());
            initiatedData.put("merchantId", merchantId);
            initiatedData.put("gateway", order.gateway());
            initiatedData.put("gatewayOrderId", order.gatewayOrderId());
            initiatedData.put("status", saved.getStatus().name());
            outboxService.enqueue(
                    "PAYMENT",
                    saved.getId(),
                    "PAYMENT_INITIATED",
                    initiatedData
            );
            return saved;
        });
        return PaymentResponse.from(updated);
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

        if (saved.getStatus() == PaymentStatus.SUCCEEDED) {
            ledgerService.recordPaymentSucceeded(
                    saved.getId(),
                    saved.getMerchantId(),
                    saved.getAmount(),
                    saved.getCurrency()
            );
        }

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
        Map<String, Object> processedData = new LinkedHashMap<>();
        processedData.put("paymentId", saved.getId());
        processedData.put("merchantId", principal.merchantId());
        processedData.put("amount", saved.getAmount());
        processedData.put("currency", saved.getCurrency());
        processedData.put("status", saved.getStatus().name());
        outboxService.enqueue(
                "PAYMENT",
                saved.getId(),
                "PAYMENT_" + saved.getStatus().name(),
                processedData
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
