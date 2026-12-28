package com.payments.demo.common.validation;

import com.payments.demo.common.exception.InvalidRequestException;

/**
 * Normalizes the optional {@code Idempotency-Key} header.
 */
public final class IdempotencyKeys {

    private static final int MAX_LENGTH = 255;

    private IdempotencyKeys() {
    }

    /**
     * Returns the trimmed key, or {@code null} when the caller did not send one.
     */
    public static String normalize(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return null;
        }
        String key = rawKey.trim();
        if (key.length() > MAX_LENGTH) {
            throw new InvalidRequestException("Idempotency-Key must be at most " + MAX_LENGTH + " characters");
        }
        return key;
    }
}
