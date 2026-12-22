package com.payments.demo.refund.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.GatewayCallBlockedException;
import com.payments.demo.common.exception.GatewayUnavailableException;
import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.common.security.MerchantPrincipal;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates merchant-isolated partial and full refunds with idempotency, optimistic locking,
 * non-transactional gateway calls, double-entry ledger postings, audit logs, and outbox events.
 */
@Service
public class RefundService {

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
        String normalizedKey = normalizeOptional(idempotencyKey);
        String normalizedReason = normalizeOptional(request.reason());

        if (normalizedKey != null) {
            Optional<Refund> existing = refundRepository
                    .findByMerchantIdAndIdempotencyKey(merchantId, normalizedKey);
            if (existing.isPresent()) {
                return replayOrThrowConflict(existing.get(), paymentId, request.amount());
            }
        }

        ReservedRefund reservation;
        try {
            reservation = transactionOperations.execute(status -> {
                Payment payment = findPaymentOrThrow(merchantId, paymentId);
                payment.reserveRefund(request.amount());
                Payment savedPayment = paymentRepository.saveAndFlush(payment);

                Refund createdRefund = refundRepository.saveAndFlush(new Refund(
                        savedPayment.getId(),
                        merchantId,
                        request.amount(),
                        savedPayment.getCurrency(),
                        normalizedKey,
                        normalizedReason
                ));

                auditService.record(
                        merchantId,
                        principal.role(),
                        "REFUND_CREATED",
                        "REFUND",
                        createdRefund.getId(),
                        null,
                        "paymentId=" + savedPayment.getId()
                                + ",amount=" + createdRefund.getAmount()
                                + ",status=" + createdRefund.getStatus(),
                        normalizedReason
                );
                return new ReservedRefund(
                        createdRefund.getId(),
                        savedPayment.getGatewayOrderId(),
                        savedPayment.getCurrency(),
                        RefundResponse.from(createdRefund)
                );
            });
        } catch (DataIntegrityViolationException ex) {
            if (normalizedKey == null) {
                throw ex;
            }
            Refund existing = refundRepository
                    .findByMerchantIdAndIdempotencyKey(merchantId, normalizedKey)
                    .orElseThrow(() -> ex);
            return replayOrThrowConflict(existing, paymentId, request.amount());
        }

        GatewayRefundResult gatewayResult;
        try {
            gatewayResult = paymentGateway.refund(new GatewayRefundRequest(
                    reservation.refundId(),
                    paymentId,
                    reservation.gatewayOrderId(),
                    request.amount(),
                    reservation.currency()
            ));
        } catch (GatewayCallBlockedException ex) {
            markRefundFailed(principal, paymentId, reservation.refundId(), request.amount(), ex.getMessage());
            throw ex;
        } catch (GatewayUnavailableException ex) {
            // A lost reply can follow a successful refund. Keep the committed reservation.
            return new CreateRefundResult(reservation.pending(), true);
        }

        Refund finalized = transactionOperations.execute(status -> {
            Payment payment = findPaymentOrThrow(merchantId, paymentId);
            Refund refund = refundRepository.findByIdAndMerchantId(reservation.refundId(), merchantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Refund not found: " + reservation.refundId()));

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
                    merchantId,
                    principal.role(),
                    "REFUND_SUCCEEDED",
                    "REFUND",
                    savedRefund.getId(),
                    RefundStatus.PENDING.name(),
                    RefundStatus.SUCCEEDED.name(),
                    "gateway=" + gatewayResult.gateway() + ",gatewayRefundId=" + gatewayResult.gatewayRefundId()
            );
            auditService.record(
                    merchantId,
                    principal.role(),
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

        return new CreateRefundResult(RefundResponse.from(finalized), true);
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
        Refund refund = refundRepository.findByIdAndMerchantId(refundId, principal.merchantId())
                .orElseThrow(() -> new ResourceNotFoundException("Refund not found: " + refundId));
        return RefundResponse.from(refund);
    }

    private void markRefundFailed(
            MerchantPrincipal principal,
            UUID paymentId,
            UUID refundId,
            Long amount,
            String errorMessage
    ) {
        UUID merchantId = principal.merchantId();
        String truncatedReason = truncate(errorMessage, 500);
        transactionOperations.execute(status -> {
            Payment payment = findPaymentOrThrow(merchantId, paymentId);
            payment.releaseRefund(amount);
            Payment savedPayment = paymentRepository.save(payment);

            Refund refund = refundRepository.findByIdAndMerchantId(refundId, merchantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Refund not found: " + refundId));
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

    private record ReservedRefund(UUID refundId, String gatewayOrderId, String currency, RefundResponse pending) {
    }
}
