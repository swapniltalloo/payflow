package com.payments.demo.admin.api;

import com.payments.demo.merchant.api.RegisterMerchantRequest;
import com.payments.demo.merchant.domain.MerchantRole;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * Request by an administrator to create an account with a specific role.
 */
public record CreateAccountRequest(
        @NotNull(message = "account is required")
        @Valid
        RegisterMerchantRequest account,

        @NotNull(message = "role is required")
        MerchantRole role
) {
}
