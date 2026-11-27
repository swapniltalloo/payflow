package com.payments.demo.merchant.api;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/**
 * Login credentials for obtaining a JWT access token.
 */
public record LoginRequest(
        @NotBlank(message = "email is required")
        @Email(message = "email must be valid")
        String email,

        @NotBlank(message = "password is required")
        String password
) {
    public LoginRequest {
        email = email == null ? null : email.trim();
    }
}
