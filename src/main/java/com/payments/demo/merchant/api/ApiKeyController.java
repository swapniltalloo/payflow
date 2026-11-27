package com.payments.demo.merchant.api;

import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.merchant.service.MerchantAuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Endpoints for issuing, listing, and revoking a merchant's hashed API keys.
 */
@RestController
@RequestMapping("/api/v1/api-keys")
public class ApiKeyController {

    private final MerchantAuthService merchantAuthService;

    public ApiKeyController(MerchantAuthService merchantAuthService) {
        this.merchantAuthService = merchantAuthService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreateApiKeyResponse createApiKey(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @Valid @RequestBody CreateApiKeyRequest request
    ) {
        return merchantAuthService.createApiKey(principal, request);
    }

    @GetMapping
    public List<ApiKeySummaryResponse> listApiKeys(
            @AuthenticationPrincipal MerchantPrincipal principal
    ) {
        return merchantAuthService.listApiKeys(principal.merchantId());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeApiKey(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID id
    ) {
        merchantAuthService.revokeApiKey(principal, id);
    }
}
