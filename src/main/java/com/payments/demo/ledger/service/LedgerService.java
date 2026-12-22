package com.payments.demo.ledger.service;

import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.ledger.api.LedgerBalanceResponse;
import com.payments.demo.ledger.api.LedgerEntryResponse;
import com.payments.demo.ledger.domain.LedgerAccount;
import com.payments.demo.ledger.domain.LedgerAccountRepository;
import com.payments.demo.ledger.domain.LedgerAccountType;
import com.payments.demo.ledger.domain.LedgerEntry;
import com.payments.demo.ledger.domain.LedgerEntryRepository;
import com.payments.demo.ledger.domain.LedgerEntryType;
import com.payments.demo.ledger.domain.LedgerReferenceType;
import com.payments.demo.ledger.domain.LedgerTransaction;
import com.payments.demo.ledger.domain.LedgerTransactionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Maintains double-entry ledger accounts, balanced journal postings, and merchant balance queries.
 */
@Service
public class LedgerService {

    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerTransactionRepository ledgerTransactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;

    public LedgerService(
            LedgerAccountRepository ledgerAccountRepository,
            LedgerTransactionRepository ledgerTransactionRepository,
            LedgerEntryRepository ledgerEntryRepository
    ) {
        this.ledgerAccountRepository = ledgerAccountRepository;
        this.ledgerTransactionRepository = ledgerTransactionRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    /**
     * Books a succeeded payment: DEBIT {@code GATEWAY_CLEARING}, CREDIT {@code MERCHANT_PAYABLE}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public LedgerTransaction recordPaymentSucceeded(
            UUID paymentId,
            UUID merchantId,
            Long amount,
            String currency
    ) {
        String normalizedCurrency = normalizeCurrency(currency);
        String idempotencyKey = "PAYMENT_SUCCEEDED:" + paymentId;
        Optional<LedgerTransaction> existing = ledgerTransactionRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }

        LedgerAccount gatewayClearing = getOrCreateGatewayClearing(normalizedCurrency);
        LedgerAccount merchantPayable = getOrCreateMerchantPayable(merchantId, normalizedCurrency);

        return postBalancedTransfer(
                LedgerReferenceType.PAYMENT,
                paymentId,
                idempotencyKey,
                normalizedCurrency,
                "Payment succeeded: " + paymentId,
                gatewayClearing.getId(),
                merchantPayable.getId(),
                amount
        );
    }

    /**
     * Books a succeeded refund: DEBIT {@code MERCHANT_PAYABLE}, CREDIT {@code GATEWAY_CLEARING}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public LedgerTransaction recordRefundSucceeded(
            UUID refundId,
            UUID paymentId,
            UUID merchantId,
            Long amount,
            String currency
    ) {
        String normalizedCurrency = normalizeCurrency(currency);
        String idempotencyKey = "REFUND_SUCCEEDED:" + refundId;
        Optional<LedgerTransaction> existing = ledgerTransactionRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }

        LedgerAccount merchantPayable = getOrCreateMerchantPayable(merchantId, normalizedCurrency);
        LedgerAccount gatewayClearing = getOrCreateGatewayClearing(normalizedCurrency);

        return postBalancedTransfer(
                LedgerReferenceType.REFUND,
                refundId,
                idempotencyKey,
                normalizedCurrency,
                "Refund succeeded for payment " + paymentId,
                merchantPayable.getId(),
                gatewayClearing.getId(),
                amount
        );
    }

    @Transactional(readOnly = true)
    public List<LedgerBalanceResponse> getMerchantBalances(MerchantPrincipal principal) {
        UUID merchantId = principal.merchantId();
        return ledgerAccountRepository.findAllByMerchantIdOrderByCurrencyAsc(merchantId).stream()
                .map(account -> {
                    LedgerEntryRepository.AccountTotals totals = ledgerEntryRepository.summarizeAccount(account.getId());
                    long credits = totals == null || totals.getTotalCredits() == null ? 0L : totals.getTotalCredits();
                    long debits = totals == null || totals.getTotalDebits() == null ? 0L : totals.getTotalDebits();
                    return new LedgerBalanceResponse(
                            account.getId(),
                            merchantId,
                            account.getCurrency(),
                            credits,
                            debits,
                            credits - debits
                    );
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public Page<LedgerEntryResponse> getMerchantEntries(
            MerchantPrincipal principal,
            String currency,
            Pageable pageable
    ) {
        UUID merchantId = principal.merchantId();
        List<LedgerAccount> accounts;
        if (currency != null && !currency.isBlank()) {
            String normalizedCurrency = normalizeCurrency(currency);
            accounts = ledgerAccountRepository
                    .findByAccountTypeAndMerchantIdAndCurrency(
                            LedgerAccountType.MERCHANT_PAYABLE,
                            merchantId,
                            normalizedCurrency
                    )
                    .map(List::of)
                    .orElseGet(List::of);
        } else {
            accounts = ledgerAccountRepository.findAllByMerchantIdOrderByCurrencyAsc(merchantId);
        }

        if (accounts.isEmpty()) {
            return Page.empty(pageable);
        }

        List<UUID> accountIds = accounts.stream().map(LedgerAccount::getId).toList();
        Page<LedgerEntry> entries = ledgerEntryRepository.findAllByAccountIdIn(accountIds, pageable);
        if (entries.isEmpty()) {
            return entries.map(entry -> null);
        }

        Set<UUID> txIds = entries.getContent().stream()
                .map(LedgerEntry::getTransactionId)
                .collect(Collectors.toSet());
        Map<UUID, LedgerTransaction> txById = ledgerTransactionRepository.findAllById(txIds).stream()
                .collect(Collectors.toMap(LedgerTransaction::getId, Function.identity()));

        return entries.map(entry -> {
            LedgerTransaction tx = txById.get(entry.getTransactionId());
            return new LedgerEntryResponse(
                    entry.getId(),
                    entry.getTransactionId(),
                    entry.getAccountId(),
                    entry.getEntryType(),
                    entry.getAmount(),
                    entry.getCurrency(),
                    tx == null ? null : tx.getReferenceType(),
                    tx == null ? null : tx.getReferenceId(),
                    tx == null ? null : tx.getDescription(),
                    entry.getCreatedAt()
            );
        });
    }

    private LedgerTransaction postBalancedTransfer(
            LedgerReferenceType referenceType,
            UUID referenceId,
            String idempotencyKey,
            String currency,
            String description,
            UUID debitAccountId,
            UUID creditAccountId,
            Long amount
    ) {
        if (amount == null || amount <= 0) {
            throw new IllegalArgumentException("Ledger transfer amount must be positive");
        }
        if (debitAccountId.equals(creditAccountId)) {
            throw new IllegalArgumentException("Debit and credit accounts must be distinct");
        }

        LedgerTransaction tx = ledgerTransactionRepository.saveAndFlush(new LedgerTransaction(
                referenceType,
                referenceId,
                idempotencyKey,
                currency,
                description
        ));

        LedgerEntry debit = new LedgerEntry(tx.getId(), debitAccountId, LedgerEntryType.DEBIT, amount, currency);
        LedgerEntry credit = new LedgerEntry(tx.getId(), creditAccountId, LedgerEntryType.CREDIT, amount, currency);
        ledgerEntryRepository.saveAll(List.of(debit, credit));
        return tx;
    }

    private LedgerAccount getOrCreateGatewayClearing(String currency) {
        return ledgerAccountRepository
                .findByAccountTypeAndCurrencyAndMerchantIdIsNull(LedgerAccountType.GATEWAY_CLEARING, currency)
                .orElseGet(() -> {
                    ledgerAccountRepository.insertGatewayClearingIfAbsent(
                            UUID.randomUUID(),
                            currency,
                            Instant.now()
                    );
                    return ledgerAccountRepository
                            .findByAccountTypeAndCurrencyAndMerchantIdIsNull(
                                    LedgerAccountType.GATEWAY_CLEARING,
                                    currency
                            )
                            .orElseThrow();
                });
    }

    private LedgerAccount getOrCreateMerchantPayable(UUID merchantId, String currency) {
        return ledgerAccountRepository
                .findByAccountTypeAndMerchantIdAndCurrency(LedgerAccountType.MERCHANT_PAYABLE, merchantId, currency)
                .orElseGet(() -> {
                    ledgerAccountRepository.insertMerchantPayableIfAbsent(
                            UUID.randomUUID(),
                            merchantId,
                            currency,
                            Instant.now()
                    );
                    return ledgerAccountRepository
                            .findByAccountTypeAndMerchantIdAndCurrency(
                                    LedgerAccountType.MERCHANT_PAYABLE,
                                    merchantId,
                                    currency
                            )
                            .orElseThrow();
                });
    }

    private static String normalizeCurrency(String currency) {
        if (currency == null || currency.isBlank()) {
            throw new IllegalArgumentException("Currency must not be blank");
        }
        return currency.trim().toUpperCase(Locale.ROOT);
    }
}
