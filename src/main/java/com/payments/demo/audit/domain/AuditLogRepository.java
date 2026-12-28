package com.payments.demo.audit.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Append-only persistence gateway for {@link AuditLog} records.
 */
public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

    Page<AuditLog> findAllByEntityType(String entityType, Pageable pageable);

    List<AuditLog> findAllByEntityIdIn(Collection<UUID> entityIds);

    Page<AuditLog> findAllByEntityId(UUID entityId, Pageable pageable);

    Page<AuditLog> findAllByEntityTypeAndEntityId(String entityType, UUID entityId, Pageable pageable);
}
