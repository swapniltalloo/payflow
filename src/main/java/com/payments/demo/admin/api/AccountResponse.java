package com.payments.demo.admin.api;

import com.payments.demo.merchant.domain.Merchant;
import com.payments.demo.merchant.domain.MerchantRole;

import java.util.UUID;

/**
 * Account details returned to administrators.
 */
public record AccountResponse(UUID id, String name, String email, MerchantRole role) {

    static AccountResponse from(Merchant merchant) {
        return new AccountResponse(merchant.getId(), merchant.getName(), merchant.getEmail(), merchant.getRole());
    }
}
