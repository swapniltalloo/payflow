package com.payments.demo.common.security;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Atomic Redis fixed-window rate limiter using a Lua script for {@code INCR} + {@code EXPIRE}.
 */
@Component
public class FixedWindowRedisRateLimiter implements RateLimiter {

    private static final DefaultRedisScript<List> INCREMENT_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
            end
            local ttl = redis.call('TTL', KEYS[1])
            return {current, ttl}
            """,
            List.class
    );

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    public FixedWindowRedisRateLimiter(ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this.redisTemplateProvider = redisTemplateProvider;
    }

    @Override
    @SuppressWarnings("unchecked")
    public RateLimitDecision check(String key, int maxRequests, long windowSeconds) {
        StringRedisTemplate redisTemplate = redisTemplateProvider.getIfAvailable();
        if (redisTemplate == null) {
            return new RateLimitDecision(true, maxRequests, 0L);
        }
        List<Long> result = redisTemplate.execute(
                INCREMENT_SCRIPT,
                List.of(key),
                String.valueOf(windowSeconds)
        );
        if (result == null || result.size() < 2) {
            return new RateLimitDecision(true, maxRequests, 0L);
        }
        long current = ((Number) result.get(0)).longValue();
        long ttl = Math.max(((Number) result.get(1)).longValue(), 1L);
        boolean allowed = current <= maxRequests;
        long remaining = Math.max(0L, maxRequests - current);
        return new RateLimitDecision(allowed, remaining, allowed ? 0L : ttl);
    }
}
