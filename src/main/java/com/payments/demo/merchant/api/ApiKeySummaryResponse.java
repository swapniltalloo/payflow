package com.payments.demo.merchant.api;

import com.payments.demo.merchant.domain.ApiKey;

import java.time.Instant;
import java.util.UUID;

/**
 * Safe API key metadata listing (omits hashes and raw secrets).
 */
public record ApiKeySummaryResponse(
        UUID id,
        String name,
        String keyPrefix,
        boolean revoked,
        Instant createdAt,
        Instant lastUsedAt
) {
    public static ApiKeySummaryResponse from(ApiKey key) {
        return new ApiKeySummaryResponse(
                key.getId(),
                key.getName(),
                key.getKeyPrefix(),
                key.isRevoked(),
                key.getCreatedAt(),
                key.getLastUsedAt()
        );
    }
}
