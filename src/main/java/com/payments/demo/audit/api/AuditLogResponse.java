package com.payments.demo.audit.api;

import com.payments.demo.audit.domain.AuditLog;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only API representation of an {@link AuditLog} entry.
 */
public record AuditLogResponse(
        UUID id,
        UUID actorId,
        String actorRole,
        String action,
        String entityType,
        UUID entityId,
        String previousValue,
        String newValue,
        String reason,
        Instant createdAt
) {
    public static AuditLogResponse from(AuditLog entry) {
        return new AuditLogResponse(
                entry.getId(),
                entry.getActorId(),
                entry.getActorRole(),
                entry.getAction(),
                entry.getEntityType(),
                entry.getEntityId(),
                entry.getPreviousValue(),
                entry.getNewValue(),
                entry.getReason(),
                entry.getCreatedAt()
        );
    }
}
