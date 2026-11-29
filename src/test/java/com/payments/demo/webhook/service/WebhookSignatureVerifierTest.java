package com.payments.demo.webhook.service;

import com.payments.demo.common.exception.InvalidWebhookSignatureException;
import com.payments.demo.common.exception.UnsupportedGatewayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignatureVerifierTest {

    private WebhookSignatureVerifier verifier;

    @BeforeEach
    void setUp() {
        WebhookProperties props = new WebhookProperties();
        props.setSecrets(Map.of("mock", "unit-test-secret-key-2026"));
        verifier = new WebhookSignatureVerifier(props);
    }

    @Test
    void acceptsValidHexAndPrefixedSignatures() {
        String payload = "{\"eventId\":\"evt_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\"gw_ord_1\"}";
        String signature = verifier.sign("mock", payload);

        assertThatCode(() -> verifier.verifyOrThrow("mock", payload, signature))
                .doesNotThrowAnyException();
        assertThatCode(() -> verifier.verifyOrThrow("MOCK", payload, "sha256=" + signature.toUpperCase()))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsMissingOrTamperedSignature() {
        String payload = "{\"eventId\":\"evt_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\"gw_ord_1\"}";
        String signature = verifier.sign("mock", payload);
        String tamperedPayload = "{\"eventId\":\"evt_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\"gw_ord_2\"}";

        assertThatThrownBy(() -> verifier.verifyOrThrow("mock", payload, null))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> verifier.verifyOrThrow("mock", payload, "   "))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> verifier.verifyOrThrow("mock", tamperedPayload, signature))
                .isInstanceOf(InvalidWebhookSignatureException.class);
    }

    @Test
    void rejectsUnsupportedGateway() {
        assertThatThrownBy(() -> verifier.verifyOrThrow("unknown", "{}", "abc"))
                .isInstanceOf(UnsupportedGatewayException.class);
    }
}
