package com.payments.demo.reconciliation.service;

import com.payments.demo.ledger.domain.LedgerEntryRepository;
import com.payments.demo.ledger.domain.LedgerReferenceType;
import com.payments.demo.ledger.domain.LedgerTransaction;
import com.payments.demo.ledger.domain.LedgerTransactionRepository;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.reconciliation.api.ReconciliationMismatch;
import com.payments.demo.reconciliation.api.ReconciliationReport;
import com.payments.demo.refund.domain.Refund;
import com.payments.demo.refund.domain.RefundRepository;
import com.payments.demo.refund.domain.RefundStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Verifies cross-table financial invariants across ledger journals, payments, and refunds.
 */
@Service
public class ReconciliationService {

    private static final Duration STALE_REFUND_AGE = Duration.ofHours(23);

    private final LedgerTransactionRepository ledgerTransactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;

    public ReconciliationService(
            LedgerTransactionRepository ledgerTransactionRepository,
            LedgerEntryRepository ledgerEntryRepository,
            PaymentRepository paymentRepository,
            RefundRepository refundRepository
    ) {
        this.ledgerTransactionRepository = ledgerTransactionRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
    }

    /**
     * REPEATABLE_READ gives every query below the same snapshot; otherwise a payment settling between two
     * queries would look like a mismatch.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReconciliationReport runReport() {
        List<ReconciliationMismatch> mismatches = new ArrayList<>();

        List<LedgerTransaction> allTransactions = ledgerTransactionRepository.findAll();
        Map<UUID, LedgerEntryRepository.TransactionTotals> totalsByTx = ledgerEntryRepository
                .summarizeAllTransactions().stream()
                .collect(Collectors.toMap(
                        LedgerEntryRepository.TransactionTotals::getTransactionId,
                        Function.identity()
                ));

        for (LedgerTransaction tx : allTransactions) {
            LedgerEntryRepository.TransactionTotals totals = totalsByTx.get(tx.getId());
            if (totals == null) {
                mismatches.add(new ReconciliationMismatch(
                        "UNBALANCED_LEDGER_TRANSACTION",
                        tx.getId(),
                        "Ledger transaction has no entries"
                ));
                continue;
            }
            long debits = totals.getTotalDebits() == null ? 0L : totals.getTotalDebits();
            long credits = totals.getTotalCredits() == null ? 0L : totals.getTotalCredits();
            if (debits <= 0 || debits != credits) {
                mismatches.add(new ReconciliationMismatch(
                        "UNBALANCED_LEDGER_TRANSACTION",
                        tx.getId(),
                        "debits=" + debits + ", credits=" + credits
                ));
            }
        }

        List<Payment> payments = paymentRepository.findAll();
        if (payments.isEmpty()) {
            return new ReconciliationReport(
                    Instant.now(),
                    allTransactions.size(),
                    0,
                    mismatches.isEmpty(),
                    mismatches
            );
        }

        Map<UUID, List<Refund>> refundsByPayment = refundRepository.findAll().stream()
                .collect(Collectors.groupingBy(Refund::getPaymentId));

        Map<UUID, LedgerTransaction> paymentTxByPaymentId = allTransactions.stream()
                .filter(tx -> tx.getReferenceType() == LedgerReferenceType.PAYMENT)
                .collect(Collectors.toMap(LedgerTransaction::getReferenceId, Function.identity(), (a, b) -> a));

        Map<UUID, LedgerTransaction> refundTxByRefundId = allTransactions.stream()
                .filter(tx -> tx.getReferenceType() == LedgerReferenceType.REFUND)
                .collect(Collectors.toMap(LedgerTransaction::getReferenceId, Function.identity(), (a, b) -> a));

        Map<UUID, Long> merchantNetByTxId = ledgerEntryRepository.summarizeMerchantPayableByTransaction().stream()
                .collect(Collectors.toMap(
                        LedgerEntryRepository.TransactionNetAmount::getTransactionId,
                        row -> row.getNetAmount() == null ? 0L : row.getNetAmount()
                ));

        for (Payment payment : payments) {
            List<Refund> refunds = refundsByPayment.getOrDefault(payment.getId(), List.of());
            long succeededRefundSum = refunds.stream()
                    .filter(r -> r.getStatus() == RefundStatus.SUCCEEDED)
                    .mapToLong(Refund::getAmount)
                    .sum();
            long pendingRefundSum = refunds.stream()
                    .filter(r -> r.getStatus() == RefundStatus.PENDING)
                    .mapToLong(Refund::getAmount)
                    .sum();
            refunds.stream()
                    .filter(r -> r.getStatus() == RefundStatus.PENDING && r.getCreatedAt() != null)
                    .filter(r -> r.getCreatedAt().isBefore(Instant.now().minus(STALE_REFUND_AGE)))
                    .forEach(r -> mismatches.add(new ReconciliationMismatch(
                            "STALE_PENDING_REFUND",
                            r.getId(),
                            "Pending since " + r.getCreatedAt() + "; check the outcome with the gateway"
                    )));
            long recordedRefunded = payment.getRefundedAmount() == null ? 0L : payment.getRefundedAmount();

            if (recordedRefunded != succeededRefundSum + pendingRefundSum || recordedRefunded > payment.getAmount()) {
                mismatches.add(new ReconciliationMismatch(
                        "PAYMENT_REFUND_MISMATCH",
                        payment.getId(),
                        "payment.refundedAmount=" + recordedRefunded
                                + ", expected=" + (succeededRefundSum + pendingRefundSum)
                                + ", payment.amount=" + payment.getAmount()
                ));
            }

            if (!statusMatchesRefunds(payment.getStatus(), payment.getAmount(), succeededRefundSum, recordedRefunded)) {
                mismatches.add(new ReconciliationMismatch(
                        "PAYMENT_STATUS_MISMATCH",
                        payment.getId(),
                        "status=" + payment.getStatus()
                                + ", amount=" + payment.getAmount()
                                + ", succeededRefundSum=" + succeededRefundSum
                ));
            }

            if (isSettledStatus(payment.getStatus())) {
                verifyPaymentLedger(
                        payment,
                        refunds,
                        succeededRefundSum,
                        paymentTxByPaymentId,
                        refundTxByRefundId,
                        merchantNetByTxId,
                        mismatches
                );
            } else if (paymentTxByPaymentId.containsKey(payment.getId())) {
                mismatches.add(new ReconciliationMismatch(
                        "PAYMENT_LEDGER_MISMATCH",
                        payment.getId(),
                        "Ledger credits a payment that is " + payment.getStatus()
                ));
            }
        }

        return new ReconciliationReport(
                Instant.now(),
                allTransactions.size(),
                payments.size(),
                mismatches.isEmpty(),
                mismatches
        );
    }

    private static void verifyPaymentLedger(
            Payment payment,
            List<Refund> refunds,
            long succeededRefundSum,
            Map<UUID, LedgerTransaction> paymentTxByPaymentId,
            Map<UUID, LedgerTransaction> refundTxByRefundId,
            Map<UUID, Long> merchantNetByTxId,
            List<ReconciliationMismatch> mismatches
    ) {
        LedgerTransaction paymentTx = paymentTxByPaymentId.get(payment.getId());
        if (paymentTx == null) {
            mismatches.add(new ReconciliationMismatch(
                    "PAYMENT_LEDGER_MISMATCH",
                    payment.getId(),
                    "Missing PAYMENT ledger transaction for settled payment"
            ));
            return;
        }

        long actualNet = merchantNetByTxId.getOrDefault(paymentTx.getId(), 0L);
        for (Refund refund : refunds) {
            if (refund.getStatus() != RefundStatus.SUCCEEDED) {
                continue;
            }
            LedgerTransaction refundTx = refundTxByRefundId.get(refund.getId());
            if (refundTx == null) {
                mismatches.add(new ReconciliationMismatch(
                        "PAYMENT_LEDGER_MISMATCH",
                        payment.getId(),
                        "Missing REFUND ledger transaction for succeeded refund " + refund.getId()
                ));
                return;
            }
            actualNet += merchantNetByTxId.getOrDefault(refundTx.getId(), 0L);
        }

        long expectedNet = payment.getAmount() - succeededRefundSum;
        if (actualNet != expectedNet) {
            mismatches.add(new ReconciliationMismatch(
                    "PAYMENT_LEDGER_MISMATCH",
                    payment.getId(),
                    "expectedNet=" + expectedNet + ", actualNet=" + actualNet
            ));
        }
    }

    private static boolean isSettledStatus(PaymentStatus status) {
        return status == PaymentStatus.SUCCEEDED
                || status == PaymentStatus.PARTIALLY_REFUNDED
                || status == PaymentStatus.REFUNDED;
    }

    private static boolean statusMatchesRefunds(
            PaymentStatus status,
            long paymentAmount,
            long succeededRefundSum,
            long recordedRefunded
    ) {
        return switch (status) {
            case CREATED, PROCESSING, FAILED -> succeededRefundSum == 0 && recordedRefunded == 0;
            case SUCCEEDED -> succeededRefundSum == 0;
            case PARTIALLY_REFUNDED -> succeededRefundSum > 0 && succeededRefundSum < paymentAmount;
            case REFUNDED -> succeededRefundSum == paymentAmount;
        };
    }
}
