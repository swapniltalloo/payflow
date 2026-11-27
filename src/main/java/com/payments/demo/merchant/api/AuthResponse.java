package com.payments.demo.merchant.api;

import com.payments.demo.merchant.domain.MerchantRole;

import java.util.UUID;

/**
 * Authentication response containing a short-lived JWT access token.
 */
public record AuthResponse(
        String token,
        String tokenType,
        long expiresInSeconds,
        UUID merchantId,
        String name,
        String email,
        MerchantRole role
) {
}
