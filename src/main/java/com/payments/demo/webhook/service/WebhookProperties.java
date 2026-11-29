package com.payments.demo.webhook.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.HashMap;
import java.util.Map;

/**
 * Binds per-gateway webhook signing secrets from {@code app.webhooks.secrets.*}.
 */
@ConfigurationProperties(prefix = "app.webhooks")
public class WebhookProperties {

    private Map<String, String> secrets = new HashMap<>();

    public Map<String, String> getSecrets() {
        return secrets;
    }

    public void setSecrets(Map<String, String> secrets) {
        this.secrets = secrets;
    }
}
