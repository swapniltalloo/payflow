package com.payments.demo.common.security;

/**
 * Fixed-window rate limiter contract.
 */
public interface RateLimiter {

    RateLimitDecision check(String key, int maxRequests, long windowSeconds);

    record RateLimitDecision(boolean allowed, long remaining, long retryAfterSeconds) {
    }
}
