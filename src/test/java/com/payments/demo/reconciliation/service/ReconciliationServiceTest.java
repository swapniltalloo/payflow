package com.payments.demo.reconciliation.service;

import com.payments.demo.ledger.domain.LedgerEntryRepository;
import com.payments.demo.ledger.domain.LedgerReferenceType;
import com.payments.demo.ledger.domain.LedgerTransaction;
import com.payments.demo.ledger.domain.LedgerTransactionRepository;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.reconciliation.api.ReconciliationReport;
import com.payments.demo.refund.domain.Refund;
import com.payments.demo.refund.domain.RefundRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReconciliationServiceTest {

    @Mock
    private LedgerTransactionRepository ledgerTransactionRepository;

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private RefundRepository refundRepository;

    private ReconciliationService reconciliationService;

    @BeforeEach
    void setUp() {
        reconciliationService = new ReconciliationService(
                ledgerTransactionRepository,
                ledgerEntryRepository,
                paymentRepository,
                refundRepository
        );
    }

    @Test
    void returnsHealthyReportWhenLedgerPaymentsAndRefundsMatch() {
        UUID paymentId = UUID.randomUUID();
        UUID refundId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        UUID payTxId = UUID.randomUUID();
        UUID refTxId = UUID.randomUUID();

        Payment payment = new Payment(merchantId, 49900L, "INR");
        ReflectionTestUtils.setField(payment, "id", paymentId);
        payment.transitionTo(PaymentStatus.PROCESSING);
        payment.transitionTo(PaymentStatus.SUCCEEDED);
        payment.reserveRefund(15000L);
        payment.applyRefundCompletionStatus(false);

        Refund refund = new Refund(paymentId, merchantId, 15000L, "INR", null, null);
        ReflectionTestUtils.setField(refund, "id", refundId);
        refund.markSucceeded("mock", "gw_ref_1");

        LedgerTransaction payTx = new LedgerTransaction(
                LedgerReferenceType.PAYMENT, paymentId, "PAYMENT_SUCCEEDED:" + paymentId, "INR", "Pay");
        ReflectionTestUtils.setField(payTx, "id", payTxId);
        LedgerTransaction refTx = new LedgerTransaction(
                LedgerReferenceType.REFUND, refundId, "REFUND_SUCCEEDED:" + refundId, "INR", "Ref");
        ReflectionTestUtils.setField(refTx, "id", refTxId);

        LedgerEntryRepository.TransactionTotals payTotals = totals(payTxId, 49900L, 49900L);
        LedgerEntryRepository.TransactionTotals refTotals = totals(refTxId, 15000L, 15000L);
        LedgerEntryRepository.TransactionNetAmount payNet = netAmount(payTxId, 49900L);
        LedgerEntryRepository.TransactionNetAmount refNet = netAmount(refTxId, -15000L);

        when(ledgerTransactionRepository.findAll()).thenReturn(List.of(payTx, refTx));
        when(ledgerEntryRepository.summarizeAllTransactions()).thenReturn(List.of(payTotals, refTotals));
        when(paymentRepository.findAll()).thenReturn(List.of(payment));
        when(refundRepository.findAllByPaymentIdIn(List.of(paymentId))).thenReturn(List.of(refund));
        when(ledgerEntryRepository.summarizeMerchantPayableByTransaction()).thenReturn(List.of(payNet, refNet));

        ReconciliationReport report = reconciliationService.runReport();

        assertThat(report.healthy()).isTrue();
        assertThat(report.mismatches()).isEmpty();
        assertThat(report.totalLedgerTransactionsChecked()).isEqualTo(2);
        assertThat(report.totalPaymentsChecked()).isEqualTo(1);
    }

    @Test
    void detectsUnbalancedLedgerTransactionAndMissingPaymentLedgerPosting() {
        UUID paymentId = UUID.randomUUID();
        UUID payTxId = UUID.randomUUID();

        Payment payment = new Payment(UUID.randomUUID(), 10000L, "INR");
        ReflectionTestUtils.setField(payment, "id", paymentId);
        payment.transitionTo(PaymentStatus.PROCESSING);
        payment.transitionTo(PaymentStatus.SUCCEEDED);

        LedgerTransaction unbalancedTx = new LedgerTransaction(
                LedgerReferenceType.PAYMENT, UUID.randomUUID(), "OTHER", "INR", "Bad");
        ReflectionTestUtils.setField(unbalancedTx, "id", payTxId);

        LedgerEntryRepository.TransactionTotals badTotals = totals(payTxId, 10000L, 5000L);

        when(ledgerTransactionRepository.findAll()).thenReturn(List.of(unbalancedTx));
        when(ledgerEntryRepository.summarizeAllTransactions()).thenReturn(List.of(badTotals));
        when(paymentRepository.findAll()).thenReturn(List.of(payment));
        when(refundRepository.findAllByPaymentIdIn(List.of(paymentId))).thenReturn(List.of());
        when(ledgerEntryRepository.summarizeMerchantPayableByTransaction()).thenReturn(List.of());

        ReconciliationReport report = reconciliationService.runReport();

        assertThat(report.healthy()).isFalse();
        assertThat(report.mismatches())
                .extracting("checkType")
                .contains("UNBALANCED_LEDGER_TRANSACTION", "PAYMENT_LEDGER_MISMATCH");
    }

    private static LedgerEntryRepository.TransactionTotals totals(UUID txId, long debits, long credits) {
        LedgerEntryRepository.TransactionTotals t = mock(LedgerEntryRepository.TransactionTotals.class);
        when(t.getTransactionId()).thenReturn(txId);
        when(t.getTotalDebits()).thenReturn(debits);
        when(t.getTotalCredits()).thenReturn(credits);
        return t;
    }

    private static LedgerEntryRepository.TransactionNetAmount netAmount(UUID txId, long net) {
        LedgerEntryRepository.TransactionNetAmount n = mock(LedgerEntryRepository.TransactionNetAmount.class);
        when(n.getTransactionId()).thenReturn(txId);
        when(n.getNetAmount()).thenReturn(net);
        return n;
    }
}
