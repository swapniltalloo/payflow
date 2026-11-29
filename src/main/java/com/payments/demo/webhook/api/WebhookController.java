package com.payments.demo.webhook.api;

import com.payments.demo.webhook.service.WebhookService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Receives gateway webhook callbacks and verifies signatures over the raw request body.
 */
@RestController
@RequestMapping("/api/v1/webhooks")
public class WebhookController {

    public static final String SIGNATURE_HEADER = "X-Webhook-Signature";

    private final WebhookService webhookService;

    public WebhookController(WebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @PostMapping("/{gateway}")
    public ResponseEntity<WebhookAckResponse> receiveWebhook(
            @PathVariable String gateway,
            @RequestHeader(value = SIGNATURE_HEADER, required = false) String signature,
            @RequestBody(required = false) String rawBody
    ) {
        WebhookAckResponse response = webhookService.handleWebhook(gateway, signature, rawBody);
        return ResponseEntity.ok(response);
    }
}
