package com.payments.demo.ledger.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence gateway for immutable {@link LedgerTransaction} journals.
 */
public interface LedgerTransactionRepository extends JpaRepository<LedgerTransaction, UUID> {

    List<LedgerTransaction> findAllByReferenceIdIn(Collection<UUID> referenceIds);

    Optional<LedgerTransaction> findByIdempotencyKey(String idempotencyKey);

    List<LedgerTransaction> findAllByReferenceTypeAndReferenceId(LedgerReferenceType referenceType, UUID referenceId);
}
