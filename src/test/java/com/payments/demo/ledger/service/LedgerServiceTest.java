package com.payments.demo.ledger.service;

import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.ledger.api.LedgerBalanceResponse;
import com.payments.demo.ledger.domain.LedgerAccount;
import com.payments.demo.ledger.domain.LedgerAccountRepository;
import com.payments.demo.ledger.domain.LedgerAccountType;
import com.payments.demo.ledger.domain.LedgerEntry;
import com.payments.demo.ledger.domain.LedgerEntryRepository;
import com.payments.demo.ledger.domain.LedgerEntryType;
import com.payments.demo.ledger.domain.LedgerReferenceType;
import com.payments.demo.ledger.domain.LedgerTransaction;
import com.payments.demo.ledger.domain.LedgerTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LedgerServiceTest {

    @Mock
    private LedgerAccountRepository ledgerAccountRepository;

    @Mock
    private LedgerTransactionRepository ledgerTransactionRepository;

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    private LedgerService ledgerService;

    @BeforeEach
    void setUp() {
        ledgerService = new LedgerService(
                ledgerAccountRepository,
                ledgerTransactionRepository,
                ledgerEntryRepository
        );
    }

    @Test
    void recordPaymentSucceededPostsBalancedDebitClearingAndCreditMerchantPayable() {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        UUID clearingId = UUID.randomUUID();
        UUID merchantAccId = UUID.randomUUID();
        UUID txId = UUID.randomUUID();

        LedgerAccount clearing = new LedgerAccount(LedgerAccountType.GATEWAY_CLEARING, null, "INR");
        ReflectionTestUtils.setField(clearing, "id", clearingId);
        LedgerAccount merchantAcc = new LedgerAccount(LedgerAccountType.MERCHANT_PAYABLE, merchantId, "INR");
        ReflectionTestUtils.setField(merchantAcc, "id", merchantAccId);

        when(ledgerTransactionRepository.findByIdempotencyKey("PAYMENT_SUCCEEDED:" + paymentId))
                .thenReturn(Optional.empty());
        when(ledgerAccountRepository.findByAccountTypeAndCurrencyAndMerchantIdIsNull(
                LedgerAccountType.GATEWAY_CLEARING, "INR"))
                .thenReturn(Optional.of(clearing));
        when(ledgerAccountRepository.findByAccountTypeAndMerchantIdAndCurrency(
                LedgerAccountType.MERCHANT_PAYABLE, merchantId, "INR"))
                .thenReturn(Optional.of(merchantAcc));
        when(ledgerTransactionRepository.saveAndFlush(any(LedgerTransaction.class))).thenAnswer(inv -> {
            LedgerTransaction tx = inv.getArgument(0);
            ReflectionTestUtils.setField(tx, "id", txId);
            return tx;
        });

        LedgerTransaction tx = ledgerService.recordPaymentSucceeded(paymentId, merchantId, 49900L, " inr ");

        assertThat(tx.getReferenceType()).isEqualTo(LedgerReferenceType.PAYMENT);
        assertThat(tx.getReferenceId()).isEqualTo(paymentId);
        assertThat(tx.getCurrency()).isEqualTo("INR");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerEntry>> entriesCaptor = ArgumentCaptor.forClass(List.class);
        verify(ledgerEntryRepository).saveAll(entriesCaptor.capture());
        List<LedgerEntry> entries = entriesCaptor.getValue();
        assertThat(entries).hasSize(2);
        assertThat(entries.get(0).getAccountId()).isEqualTo(clearingId);
        assertThat(entries.get(0).getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
        assertThat(entries.get(0).getAmount()).isEqualTo(49900L);
        assertThat(entries.get(1).getAccountId()).isEqualTo(merchantAccId);
        assertThat(entries.get(1).getEntryType()).isEqualTo(LedgerEntryType.CREDIT);
        assertThat(entries.get(1).getAmount()).isEqualTo(49900L);
    }

    @Test
    void recordPaymentSucceededIsIdempotentOnDuplicateCall() {
        UUID paymentId = UUID.randomUUID();
        LedgerTransaction existing = new LedgerTransaction(
                LedgerReferenceType.PAYMENT,
                paymentId,
                "PAYMENT_SUCCEEDED:" + paymentId,
                "INR",
                "Payment succeeded"
        );
        when(ledgerTransactionRepository.findByIdempotencyKey("PAYMENT_SUCCEEDED:" + paymentId))
                .thenReturn(Optional.of(existing));

        LedgerTransaction result = ledgerService.recordPaymentSucceeded(paymentId, UUID.randomUUID(), 49900L, "INR");

        assertThat(result).isSameAs(existing);
        verifyNoMoreInteractions(ledgerTransactionRepository, ledgerEntryRepository, ledgerAccountRepository);
    }

    @Test
    void recordRefundSucceededPostsBalancedDebitMerchantAndCreditClearing() {
        UUID refundId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        UUID clearingId = UUID.randomUUID();
        UUID merchantAccId = UUID.randomUUID();
        UUID txId = UUID.randomUUID();

        LedgerAccount clearing = new LedgerAccount(LedgerAccountType.GATEWAY_CLEARING, null, "USD");
        ReflectionTestUtils.setField(clearing, "id", clearingId);
        LedgerAccount merchantAcc = new LedgerAccount(LedgerAccountType.MERCHANT_PAYABLE, merchantId, "USD");
        ReflectionTestUtils.setField(merchantAcc, "id", merchantAccId);

        when(ledgerTransactionRepository.findByIdempotencyKey("REFUND_SUCCEEDED:" + refundId))
                .thenReturn(Optional.empty());
        when(ledgerAccountRepository.findByAccountTypeAndMerchantIdAndCurrency(
                LedgerAccountType.MERCHANT_PAYABLE, merchantId, "USD"))
                .thenReturn(Optional.of(merchantAcc));
        when(ledgerAccountRepository.findByAccountTypeAndCurrencyAndMerchantIdIsNull(
                LedgerAccountType.GATEWAY_CLEARING, "USD"))
                .thenReturn(Optional.of(clearing));
        when(ledgerTransactionRepository.saveAndFlush(any(LedgerTransaction.class))).thenAnswer(inv -> {
            LedgerTransaction tx = inv.getArgument(0);
            ReflectionTestUtils.setField(tx, "id", txId);
            return tx;
        });

        ledgerService.recordRefundSucceeded(refundId, paymentId, merchantId, 1500L, "USD");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerEntry>> entriesCaptor = ArgumentCaptor.forClass(List.class);
        verify(ledgerEntryRepository).saveAll(entriesCaptor.capture());
        List<LedgerEntry> entries = entriesCaptor.getValue();
        assertThat(entries).hasSize(2);
        assertThat(entries.get(0).getAccountId()).isEqualTo(merchantAccId);
        assertThat(entries.get(0).getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
        assertThat(entries.get(0).getAmount()).isEqualTo(1500L);
        assertThat(entries.get(1).getAccountId()).isEqualTo(clearingId);
        assertThat(entries.get(1).getEntryType()).isEqualTo(LedgerEntryType.CREDIT);
        assertThat(entries.get(1).getAmount()).isEqualTo(1500L);
    }

    @Test
    void getMerchantBalancesComputesCreditsMinusDebits() {
        UUID merchantId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        MerchantPrincipal principal = new MerchantPrincipal(merchantId, "m@test.com", "MERCHANT");
        LedgerAccount account = new LedgerAccount(LedgerAccountType.MERCHANT_PAYABLE, merchantId, "INR");
        ReflectionTestUtils.setField(account, "id", accountId);

        LedgerEntryRepository.AccountTotals totals = mock(LedgerEntryRepository.AccountTotals.class);
        when(totals.getTotalCredits()).thenReturn(49900L);
        when(totals.getTotalDebits()).thenReturn(15000L);
        when(ledgerAccountRepository.findAllByMerchantIdOrderByCurrencyAsc(merchantId))
                .thenReturn(List.of(account));
        when(ledgerEntryRepository.summarizeAccount(accountId)).thenReturn(totals);

        List<LedgerBalanceResponse> balances = ledgerService.getMerchantBalances(principal);

        assertThat(balances).hasSize(1);
        assertThat(balances.get(0).availableBalance()).isEqualTo(34900L);
        assertThat(balances.get(0).totalCredits()).isEqualTo(49900L);
        assertThat(balances.get(0).totalDebits()).isEqualTo(15000L);
    }
}
