package com.payments.demo.webhook.domain;

/**
 * Processing lifecycle states for a received gateway webhook event.
 */
public enum WebhookEventStatus {
    RECEIVED,
    PROCESSED,
    IGNORED,
    FAILED
}
