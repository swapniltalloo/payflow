package com.payments.demo.ledger.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence gateway for {@link LedgerAccount} rows.
 */
public interface LedgerAccountRepository extends JpaRepository<LedgerAccount, UUID> {

    Optional<LedgerAccount> findByAccountTypeAndCurrencyAndMerchantIdIsNull(
            LedgerAccountType accountType,
            String currency
    );

    Optional<LedgerAccount> findByAccountTypeAndMerchantIdAndCurrency(
            LedgerAccountType accountType,
            UUID merchantId,
            String currency
    );

    List<LedgerAccount> findAllByMerchantIdOrderByCurrencyAsc(UUID merchantId);

    @Modifying
    @Query(value = """
            INSERT INTO ledger_accounts (id, account_type, merchant_id, currency, created_at)
            VALUES (:id, 'GATEWAY_CLEARING', NULL, :currency, :createdAt)
            ON CONFLICT (account_type, currency) WHERE merchant_id IS NULL DO NOTHING
            """, nativeQuery = true)
    void insertGatewayClearingIfAbsent(
            @Param("id") UUID id,
            @Param("currency") String currency,
            @Param("createdAt") Instant createdAt
    );

    @Modifying
    @Query(value = """
            INSERT INTO ledger_accounts (id, account_type, merchant_id, currency, created_at)
            VALUES (:id, 'MERCHANT_PAYABLE', :merchantId, :currency, :createdAt)
            ON CONFLICT (account_type, merchant_id, currency) WHERE merchant_id IS NOT NULL DO NOTHING
            """, nativeQuery = true)
    void insertMerchantPayableIfAbsent(
            @Param("id") UUID id,
            @Param("merchantId") UUID merchantId,
            @Param("currency") String currency,
            @Param("createdAt") Instant createdAt
    );
}
