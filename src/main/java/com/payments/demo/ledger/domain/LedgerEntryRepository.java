package com.payments.demo.ledger.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Persistence gateway for immutable {@link LedgerEntry} debit/credit lines.
 */
public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {

    List<LedgerEntry> findAllByTransactionId(UUID transactionId);

    Page<LedgerEntry> findAllByAccountIdIn(Collection<UUID> accountIds, Pageable pageable);

    @Query("""
            SELECT
                COALESCE(SUM(CASE WHEN e.entryType = com.payments.demo.ledger.domain.LedgerEntryType.CREDIT THEN e.amount ELSE 0 END), 0) AS totalCredits,
                COALESCE(SUM(CASE WHEN e.entryType = com.payments.demo.ledger.domain.LedgerEntryType.DEBIT THEN e.amount ELSE 0 END), 0) AS totalDebits
            FROM LedgerEntry e
            WHERE e.accountId = :accountId
            """)
    AccountTotals summarizeAccount(@Param("accountId") UUID accountId);

    @Query("""
            SELECT
                e.transactionId AS transactionId,
                COALESCE(SUM(CASE WHEN e.entryType = com.payments.demo.ledger.domain.LedgerEntryType.DEBIT THEN e.amount ELSE 0 END), 0) AS totalDebits,
                COALESCE(SUM(CASE WHEN e.entryType = com.payments.demo.ledger.domain.LedgerEntryType.CREDIT THEN e.amount ELSE 0 END), 0) AS totalCredits
            FROM LedgerEntry e
            GROUP BY e.transactionId
            """)
    List<TransactionTotals> summarizeAllTransactions();

    @Query("""
            SELECT
                e.transactionId AS transactionId,
                COALESCE(SUM(CASE WHEN e.entryType = com.payments.demo.ledger.domain.LedgerEntryType.CREDIT THEN e.amount ELSE 0 END), 0)
                - COALESCE(SUM(CASE WHEN e.entryType = com.payments.demo.ledger.domain.LedgerEntryType.DEBIT THEN e.amount ELSE 0 END), 0) AS netAmount
            FROM LedgerEntry e
            JOIN LedgerAccount a ON e.accountId = a.id
            WHERE a.accountType = com.payments.demo.ledger.domain.LedgerAccountType.MERCHANT_PAYABLE
            GROUP BY e.transactionId
            """)
    List<TransactionNetAmount> summarizeMerchantPayableByTransaction();

    interface AccountTotals {
        Long getTotalCredits();

        Long getTotalDebits();
    }

    interface TransactionTotals {
        UUID getTransactionId();

        Long getTotalDebits();

        Long getTotalCredits();
    }

    interface TransactionNetAmount {
        UUID getTransactionId();

        Long getNetAmount();
    }
}
