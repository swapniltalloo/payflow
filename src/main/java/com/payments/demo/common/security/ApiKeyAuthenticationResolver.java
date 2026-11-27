package com.payments.demo.common.security;

import java.util.Optional;

/**
 * Resolves a raw {@code X-API-Key} header into an authenticated {@link MerchantPrincipal}.
 */
public interface ApiKeyAuthenticationResolver {

    Optional<MerchantPrincipal> authenticateApiKey(String rawKey);
}
