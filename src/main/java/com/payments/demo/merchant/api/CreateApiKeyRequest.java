package com.payments.demo.merchant.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request to issue a new hashed API key for the authenticated merchant.
 */
public record CreateApiKeyRequest(
        @NotBlank(message = "name is required")
        @Size(max = 100, message = "name must not exceed 100 characters")
        String name
) {
    public CreateApiKeyRequest {
        name = name == null ? null : name.trim();
    }
}
