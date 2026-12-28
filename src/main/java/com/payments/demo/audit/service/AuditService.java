package com.payments.demo.audit.service;

import com.payments.demo.audit.api.AuditLogResponse;
import com.payments.demo.audit.domain.AuditLog;
import com.payments.demo.audit.domain.AuditLogRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Records immutable audit entries inside the caller's database transaction and serves audit queries.
 */
@Service
public class AuditService {

    private static final int MAX_REASON_LENGTH = 255;

    private final AuditLogRepository auditLogRepository;

    public AuditService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(
            UUID actorId,
            String actorRole,
            String action,
            String entityType,
            UUID entityId,
            String previousValue,
            String newValue,
            String reason
    ) {
        AuditLog log = new AuditLog(
                actorId,
                actorRole,
                action,
                entityType,
                entityId,
                previousValue,
                newValue,
                truncate(reason)
        );
        auditLogRepository.save(log);
    }

    // audit_logs.reason is VARCHAR(255); a long gateway message must not roll back the money movement.
    private static String truncate(String reason) {
        return reason == null || reason.length() <= MAX_REASON_LENGTH
                ? reason
                : reason.substring(0, MAX_REASON_LENGTH);
    }

    @Transactional(readOnly = true)
    public Page<AuditLogResponse> getAuditLogs(String entityType, UUID entityId, Pageable pageable) {
        Page<AuditLog> page;
        if (entityType != null && !entityType.isBlank() && entityId != null) {
            page = auditLogRepository.findAllByEntityTypeAndEntityId(entityType.trim(), entityId, pageable);
        } else if (entityType != null && !entityType.isBlank()) {
            page = auditLogRepository.findAllByEntityType(entityType.trim(), pageable);
        } else if (entityId != null) {
            page = auditLogRepository.findAllByEntityId(entityId, pageable);
        } else {
            page = auditLogRepository.findAll(pageable);
        }
        return page.map(AuditLogResponse::from);
    }
}
