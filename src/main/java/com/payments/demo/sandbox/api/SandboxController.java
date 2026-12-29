package com.payments.demo.sandbox.api;

import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.sandbox.service.SandboxService;
import com.payments.demo.webhook.api.WebhookAckResponse;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * Plays the part of the external gateway for demonstrations. Merchants can settle their own payments here,
 * so enable it only where all money is pretend.
 */
@RestController
@RequestMapping("/api/v1/sandbox")
@ConditionalOnProperty(name = "app.sandbox.enabled", havingValue = "true")
public class SandboxController {

    private final SandboxService sandboxService;

    public SandboxController(SandboxService sandboxService) {
        this.sandboxService = sandboxService;
    }

    /** Lets the web app find out whether the demo features exist. */
    @GetMapping
    public Map<String, Boolean> status() {
        return Map.of("enabled", true);
    }

    @PostMapping("/payments/{paymentId}/checkout")
    public WebhookAckResponse checkout(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID paymentId,
            @Valid @RequestBody CheckoutRequest request
    ) {
        return sandboxService.checkout(principal, paymentId, request.outcome());
    }

    @PostMapping("/seed")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void seed(@AuthenticationPrincipal MerchantPrincipal principal) {
        sandboxService.seed(principal);
    }
}
