package com.payments.demo.webhook.service;

import com.payments.demo.common.exception.InvalidWebhookSignatureException;
import com.payments.demo.common.exception.UnsupportedGatewayException;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Computes and verifies HMAC-SHA256 webhook signatures over the exact raw request body.
 */
@Component
public class WebhookSignatureVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String SIGNATURE_PREFIX = "sha256=";

    private final WebhookProperties webhookProperties;

    public WebhookSignatureVerifier(WebhookProperties webhookProperties) {
        this.webhookProperties = webhookProperties;
    }

    public void verifyOrThrow(String gateway, String rawPayload, String signatureHeader) {
        String normalizedGateway = normalizeGateway(gateway);
        String secret = resolveSecretOrThrow(normalizedGateway);

        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new InvalidWebhookSignatureException("Missing webhook signature");
        }

        String providedHex = stripPrefix(signatureHeader.trim()).toLowerCase(Locale.ROOT);
        String expectedHex = computeHexHmac(secret, rawPayload);

        byte[] providedBytes = providedHex.getBytes(StandardCharsets.UTF_8);
        byte[] expectedBytes = expectedHex.getBytes(StandardCharsets.UTF_8);

        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            throw new InvalidWebhookSignatureException("Invalid webhook signature");
        }
    }

    public String sign(String gateway, String rawPayload) {
        String secret = resolveSecretOrThrow(normalizeGateway(gateway));
        return computeHexHmac(secret, rawPayload);
    }

    private String normalizeGateway(String gateway) {
        if (gateway == null || gateway.isBlank()) {
            throw new UnsupportedGatewayException("Gateway must not be blank");
        }
        return gateway.trim().toLowerCase(Locale.ROOT);
    }

    private String resolveSecretOrThrow(String normalizedGateway) {
        String secret = webhookProperties.getSecrets().get(normalizedGateway);
        if (secret == null || secret.isBlank()) {
            throw new UnsupportedGatewayException("Unsupported gateway: " + normalizedGateway);
        }
        return secret;
    }

    private static String stripPrefix(String signature) {
        if (signature.regionMatches(true, 0, SIGNATURE_PREFIX, 0, SIGNATURE_PREFIX.length())) {
            return signature.substring(SIGNATURE_PREFIX.length()).trim();
        }
        return signature;
    }

    private static String computeHexHmac(String secret, String rawPayload) {
        if (rawPayload == null) {
            throw new InvalidWebhookSignatureException("Empty webhook payload");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            SecretKeySpec keySpec = new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8),
                    HMAC_ALGORITHM
            );
            mac.init(keySpec);
            byte[] rawHmac = mac.doFinal(rawPayload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(rawHmac);
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }
}
