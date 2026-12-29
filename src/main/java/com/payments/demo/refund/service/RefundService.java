package com.payments.demo.refund.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.GatewayCallBlockedException;
import com.payments.demo.common.exception.GatewayUnavailableException;
import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.common.validation.IdempotencyKeys;
import com.payments.demo.ledger.service.LedgerService;
import com.payments.demo.outbox.service.OutboxService;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.payment.gateway.GatewayRefundRequest;
import com.payments.demo.payment.gateway.GatewayRefundResult;
import com.payments.demo.payment.gateway.PaymentGateway;
import com.payments.demo.refund.api.CreateRefundRequest;
import com.payments.demo.refund.api.RefundResponse;
import com.payments.demo.refund.domain.Refund;
import com.payments.demo.refund.domain.RefundRepository;
import com.payments.demo.refund.domain.RefundStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates merchant-isolated partial and full refunds with idempotency, row locking,
 * non-transactional gateway calls, double-entry ledger postings, audit logs, and outbox events.
 */
@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);
    private static final String SYSTEM_ACTOR = "SYSTEM";

    private final RefundRepository refundRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentGateway paymentGateway;
    private final LedgerService ledgerService;
    private final AuditService auditService;
    private final OutboxService outboxService;
    private final TransactionOperations transactionOperations;

    public RefundService(
            RefundRepository refundRepository,
            PaymentRepository paymentRepository,
            PaymentGateway paymentGateway,
            LedgerService ledgerService,
            AuditService auditService,
            OutboxService outboxService,
            TransactionOperations transactionOperations
    ) {
        this.refundRepository = refundRepository;
        this.paymentRepository = paymentRepository;
        this.paymentGateway = paymentGateway;
        this.ledgerService = ledgerService;
        this.auditService = auditService;
        this.outboxService = outboxService;
        this.transactionOperations = transactionOperations;
    }

    /**
     * Reserves a refund, calls the external payment gateway outside any DB transaction, and
     * atomically finalizes refund state, payment status, ledger entries, audit logs, and outbox.
     */
    public CreateRefundResult createRefund(
            MerchantPrincipal principal,
            UUID paymentId,
            CreateRefundRequest request,
            String idempotencyKey
    ) {
        UUID merchantId = principal.merchantId();
        String normalizedKey = IdempotencyKeys.normalize(idempotencyKey);
        String normalizedReason = normalizeOptional(request.reason());

        Optional<Refund> alreadyStored = findByKey(merchantId, normalizedKey);
        if (alreadyStored.isPresent()) {
            return replayOrThrowConflict(alreadyStored.get(), paymentId, request.amount());
        }

        Reservation reservation;
        try {
            reservation = transactionOperations.execute(status ->
                    reserve(principal, paymentId, request.amount(), normalizedKey, normalizedReason));
        } catch (DataIntegrityViolationException ex) {
            // The same key was used at the same moment on a different payment.
            Refund existing = findByKey(merchantId, normalizedKey).orElseThrow(() -> ex);
            return replayOrThrowConflict(existing, paymentId, request.amount());
        }
        if (!reservation.created()) {
            return replayOrThrowConflict(reservation.refund(), paymentId, request.amount());
        }

        Refund refund = reservation.refund();
        GatewayRefundResult gatewayResult;
        try {
            gatewayResult = paymentGateway.refund(toGatewayRequest(refund, reservation.gatewayOrderId()));
        } catch (GatewayCallBlockedException ex) {
            // The gateway was never called, so releasing the reservation is safe.
            markRefundFailed(principal, refund, ex.getMessage());
            throw ex;
        } catch (GatewayUnavailableException ex) {
            // A lost reply can follow a successful refund. Keep the reservation for RefundRecoveryJob.
            return new CreateRefundResult(RefundResponse.from(refund), true);
        }

        Refund finalized = finalizeSucceeded(merchantId, principal.role(), refund, gatewayResult);
        return new CreateRefundResult(RefundResponse.from(finalized), true);
    }

    /**
     * Resolves refunds whose gateway outcome is unknown (lost reply, or a crash after the reservation).
     *
     * <p>It repeats the request with the same refund ID. {@link PaymentGateway} guarantees that this never
     * refunds twice, so a success reply is authoritative. Refunds created before {@code notBefore} are left
     * alone because providers forget idempotency keys; reconciliation reports those for manual review.
     *
     * @return number of refunds settled by this run
     */
    public int recoverPendingRefunds(Instant notBefore, Instant notAfter, int batchSize) {
        int settled = 0;
        for (Refund refund : refundRepository.findRecoverable(
                RefundStatus.PENDING, notBefore, notAfter, Limit.of(batchSize))) {
            transactionOperations.executeWithoutResult(status ->
                    refundRepository.recordAttempt(refund.getId(), Instant.now()));
            try {
                String gatewayOrderId = findPaymentOrThrow(refund.getMerchantId(), refund.getPaymentId())
                        .getGatewayOrderId();
                GatewayRefundResult result = paymentGateway.refund(toGatewayRequest(refund, gatewayOrderId));
                finalizeSucceeded(null, SYSTEM_ACTOR, refund, result);
                settled++;
            } catch (GatewayCallBlockedException ex) {
                log.warn("Refund recovery stopped early: circuit breaker is open");
                break;
            } catch (RuntimeException ex) {
                log.warn("Refund {} is still unresolved: {}", refund.getId(), ex.getMessage());
            }
        }
        return settled;
    }

    /**
     * Reserves the amount and stores a PENDING refund. The payment row lock makes simultaneous refunds of
     * one payment queue up, so each sees the amount left by the previous one.
     */
    private Reservation reserve(
            MerchantPrincipal principal,
            UUID paymentId,
            Long amount,
            String key,
            String reason
    ) {
        UUID merchantId = principal.merchantId();
        Payment payment = lockPaymentOrThrow(merchantId, paymentId);

        // Another request with this key may have finished while we waited for the lock.
        Optional<Refund> winner = findByKey(merchantId, key);
        if (winner.isPresent()) {
            return new Reservation(winner.get(), payment.getGatewayOrderId(), false);
        }

        payment.reserveRefund(amount);
        paymentRepository.saveAndFlush(payment);
        Refund created = refundRepository.saveAndFlush(
                new Refund(paymentId, merchantId, amount, payment.getCurrency(), key, reason));

        auditService.record(
                merchantId,
                principal.role(),
                "REFUND_CREATED",
                "REFUND",
                created.getId(),
                null,
                "paymentId=" + paymentId + ",amount=" + amount + ",status=" + created.getStatus(),
                reason
        );
        return new Reservation(created, payment.getGatewayOrderId(), true);
    }

    /**
     * Applies a confirmed gateway refund exactly once: a second caller finds the refund already settled.
     */
    private Refund finalizeSucceeded(
            UUID actorId,
            String actorRole,
            Refund pending,
            GatewayRefundResult gatewayResult
    ) {
        UUID merchantId = pending.getMerchantId();
        return transactionOperations.execute(status -> {
            Payment payment = lockPaymentOrThrow(merchantId, pending.getPaymentId());
            Refund refund = findRefundOrThrow(merchantId, pending.getId());
            if (refund.getStatus() != RefundStatus.PENDING) {
                return refund;
            }

            PaymentStatus previousPaymentStatus = payment.getStatus();
            boolean hasOtherPending = refundRepository.existsByPaymentIdAndStatusAndIdNot(
                    payment.getId(),
                    RefundStatus.PENDING,
                    refund.getId()
            );
            payment.applyRefundCompletionStatus(hasOtherPending);
            Payment savedPayment = paymentRepository.save(payment);

            refund.markSucceeded(gatewayResult.gateway(), gatewayResult.gatewayRefundId());
            Refund savedRefund = refundRepository.save(refund);

            ledgerService.recordRefundSucceeded(
                    savedRefund.getId(),
                    savedPayment.getId(),
                    merchantId,
                    savedRefund.getAmount(),
                    savedRefund.getCurrency()
            );

            auditService.record(
                    actorId,
                    actorRole,
                    "REFUND_SUCCEEDED",
                    "REFUND",
                    savedRefund.getId(),
                    RefundStatus.PENDING.name(),
                    RefundStatus.SUCCEEDED.name(),
                    "gateway=" + gatewayResult.gateway() + ",gatewayRefundId=" + gatewayResult.gatewayRefundId()
            );
            auditService.record(
                    actorId,
                    actorRole,
                    "PAYMENT_REFUNDED",
                    "PAYMENT",
                    savedPayment.getId(),
                    previousPaymentStatus.name(),
                    savedPayment.getStatus().name(),
                    "refundId=" + savedRefund.getId() + ",refundedAmount=" + savedPayment.getRefundedAmount()
            );

            outboxService.enqueue(
                    "REFUND",
                    savedRefund.getId(),
                    "REFUND_SUCCEEDED",
                    buildOutboxData(savedRefund, savedPayment)
            );
            return savedRefund;
        });
    }

    @Transactional(readOnly = true)
    public Page<RefundResponse> getRefundsForPayment(
            MerchantPrincipal principal,
            UUID paymentId,
            Pageable pageable
    ) {
        UUID merchantId = principal.merchantId();
        findPaymentOrThrow(merchantId, paymentId);
        return refundRepository.findAllByPaymentIdAndMerchantId(paymentId, merchantId, pageable)
                .map(RefundResponse::from);
    }

    @Transactional(readOnly = true)
    public RefundResponse getRefundById(MerchantPrincipal principal, UUID refundId) {
        return RefundResponse.from(findRefundOrThrow(principal.merchantId(), refundId));
    }

    private void markRefundFailed(MerchantPrincipal principal, Refund pending, String errorMessage) {
        UUID merchantId = principal.merchantId();
        String truncatedReason = truncate(errorMessage, 500);
        transactionOperations.execute(status -> {
            Payment payment = lockPaymentOrThrow(merchantId, pending.getPaymentId());
            Refund refund = findRefundOrThrow(merchantId, pending.getId());
            if (refund.getStatus() != RefundStatus.PENDING) {
                return null;
            }
            payment.releaseRefund(refund.getAmount());
            Payment savedPayment = paymentRepository.save(payment);
            refund.markFailed(truncatedReason);
            Refund savedRefund = refundRepository.save(refund);

            auditService.record(
                    merchantId,
                    principal.role(),
                    "REFUND_FAILED",
                    "REFUND",
                    savedRefund.getId(),
                    RefundStatus.PENDING.name(),
                    RefundStatus.FAILED.name(),
                    truncatedReason
            );
            outboxService.enqueue(
                    "REFUND",
                    savedRefund.getId(),
                    "REFUND_FAILED",
                    buildOutboxData(savedRefund, savedPayment)
            );
            return null;
        });
    }

    private Payment findPaymentOrThrow(UUID merchantId, UUID paymentId) {
        return paymentRepository.findByIdAndMerchantId(paymentId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentId));
    }

    private Payment lockPaymentOrThrow(UUID merchantId, UUID paymentId) {
        return paymentRepository.findForUpdate(paymentId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentId));
    }

    private Refund findRefundOrThrow(UUID merchantId, UUID refundId) {
        return refundRepository.findByIdAndMerchantId(refundId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Refund not found: " + refundId));
    }

    private Optional<Refund> findByKey(UUID merchantId, String key) {
        return key == null
                ? Optional.empty()
                : refundRepository.findByMerchantIdAndIdempotencyKey(merchantId, key);
    }

    private static GatewayRefundRequest toGatewayRequest(Refund refund, String gatewayOrderId) {
        return new GatewayRefundRequest(
                refund.getId(),
                refund.getPaymentId(),
                gatewayOrderId,
                refund.getAmount(),
                refund.getCurrency()
        );
    }

    private static CreateRefundResult replayOrThrowConflict(
            Refund existing,
            UUID expectedPaymentId,
            Long expectedAmount
    ) {
        if (!existing.getPaymentId().equals(expectedPaymentId)
                || !existing.getAmount().equals(expectedAmount)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key already used for a different refund"
            );
        }
        return new CreateRefundResult(RefundResponse.from(existing), false);
    }

    private static Map<String, Object> buildOutboxData(Refund refund, Payment payment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("refundId", refund.getId());
        data.put("paymentId", payment.getId());
        data.put("merchantId", refund.getMerchantId());
        data.put("amount", refund.getAmount());
        data.put("currency", refund.getCurrency());
        data.put("status", refund.getStatus().name());
        data.put("paymentStatus", payment.getStatus().name());
        data.put("refundedAmount", payment.getRefundedAmount());
        return data;
    }

    private static String normalizeOptional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static String truncate(String value, int maxLen) {
        if (value == null || value.isBlank()) {
            return "Gateway refund failed";
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private record Reservation(Refund refund, String gatewayOrderId, boolean created) {
    }
}
