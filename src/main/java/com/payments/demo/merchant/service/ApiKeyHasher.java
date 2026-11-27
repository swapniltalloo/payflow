package com.payments.demo.merchant.service;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Generates high-entropy API keys and computes SHA-256 hashes so raw keys are never persisted.
 */
@Component
public class ApiKeyHasher {

    private static final String KEY_PREFIX = "pf_test_";
    private static final int SECRET_BYTES = 16;

    private final SecureRandom secureRandom = new SecureRandom();

    public String generateRawKey() {
        byte[] bytes = new byte[SECRET_BYTES];
        secureRandom.nextBytes(bytes);
        return KEY_PREFIX + HexFormat.of().formatHex(bytes);
    }

    public String prefixOf(String rawKey) {
        return rawKey.length() <= 12 ? rawKey : rawKey.substring(0, 12);
    }

    public String sha256(String rawKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
