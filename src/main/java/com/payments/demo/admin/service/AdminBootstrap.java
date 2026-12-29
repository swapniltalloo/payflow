package com.payments.demo.admin.service;

import com.payments.demo.common.exception.DuplicateEmailException;
import com.payments.demo.merchant.api.RegisterMerchantRequest;
import com.payments.demo.merchant.domain.MerchantRole;
import com.payments.demo.merchant.service.MerchantAuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Creates the first administrator from {@code ADMIN_EMAIL} and {@code ADMIN_PASSWORD}. Public registration
 * only creates merchants, so without this nobody could reach the admin or auditor endpoints.
 */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);
    private static final int MIN_PASSWORD_LENGTH = 12;

    private final MerchantAuthService merchantAuthService;
    private final String email;
    private final String password;

    public AdminBootstrap(
            MerchantAuthService merchantAuthService,
            @Value("${app.bootstrap.admin-email:}") String email,
            @Value("${app.bootstrap.admin-password:}") String password
    ) {
        this.merchantAuthService = merchantAuthService;
        this.email = email.trim();
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (email.isEmpty() || password.isBlank()) {
            return;
        }
        if (password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalStateException("ADMIN_PASSWORD must be at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        try {
            merchantAuthService.createAccount(
                    new RegisterMerchantRequest("Platform Admin", email, password), MerchantRole.ADMIN, null);
            log.info("Created the initial administrator account");
        } catch (DuplicateEmailException ex) {
            log.info("Initial administrator already exists; password left unchanged");
        }
    }
}
