package com.payments.demo.admin.api;

import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.merchant.service.MerchantAuthService;
import com.payments.demo.outbox.service.OutboxService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operations reserved for platform administrators.
 */
@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    private final MerchantAuthService merchantAuthService;
    private final OutboxService outboxService;

    public AdminController(MerchantAuthService merchantAuthService, OutboxService outboxService) {
        this.merchantAuthService = merchantAuthService;
        this.outboxService = outboxService;
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse createAccount(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @Valid @RequestBody CreateAccountRequest request
    ) {
        return AccountResponse.from(merchantAuthService.createAccount(
                request.account(), request.role(), principal.merchantId()));
    }

    @PostMapping("/outbox/requeue-failed")
    public RequeueResponse requeueFailedEvents() {
        return new RequeueResponse(outboxService.requeueFailed());
    }

    /**
     * Number of outbox events moved from FAILED back to PENDING.
     */
    public record RequeueResponse(int requeued) {
    }
}
