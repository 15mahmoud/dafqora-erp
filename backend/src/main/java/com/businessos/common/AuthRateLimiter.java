package com.businessos.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory sliding-window rate limiter protecting sensitive authentication
 * endpoints against brute-force and credential-stuffing attacks.
 */
@Component
public class AuthRateLimiter {

    private final int maxAttempts;
    private final long windowSeconds;
    private final Map<String, Deque<Long>> buckets = new ConcurrentHashMap<>();

    public AuthRateLimiter(
            @Value("${app.security.rate-limit.auth-max-attempts:20}") int maxAttempts,
            @Value("${app.security.rate-limit.auth-window-seconds:60}") long windowSeconds) {
        this.maxAttempts = maxAttempts;
        this.windowSeconds = windowSeconds;
    }

    public void checkAllowed(String key) {
        if (maxAttempts <= 0) {
            return;
        }
        long now = Instant.now().getEpochSecond();
        long cutoff = now - windowSeconds;
        Deque<Long> timestamps = buckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxAttempts) {
                throw BusinessException.tooManyRequests(
                        "RATE_LIMIT_EXCEEDED",
                        "تم تجاوز الحد المسموح من المحاولات، يرجى الانتظار قليلاً ثم إعادة المحاولة");
            }
            timestamps.addLast(now);
        }
    }

    public void clearAll() {
        buckets.clear();
    }
}
