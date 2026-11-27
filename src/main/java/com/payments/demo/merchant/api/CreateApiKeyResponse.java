package com.payments.demo.merchant.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Returned once upon API key creation; {@code apiKey} is never retrievable again.
 */
public record CreateApiKeyResponse(
        UUID id,
        String name,
        String keyPrefix,
        String apiKey,
        Instant createdAt
) {
}
