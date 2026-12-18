package com.domesly.supplierwebhook.service.enrichment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;

/** Per-application-instance token bucket for outbound vendor calls. */
@Component
public class TokenBucketRateLimiter {
    private final double capacity;
    private final double refillPerSecond;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TokenBucketRateLimiter(
            @Value("${app.vendor-rate-limit.capacity:10}") double capacity,
            @Value("${app.vendor-rate-limit.refill-per-second:5}") double refillPerSecond) {
        if (capacity < 1 || refillPerSecond <= 0) {
            throw new IllegalArgumentException("Vendor token-bucket settings must be positive");
        }
        this.capacity = capacity;
        this.refillPerSecond = refillPerSecond;
    }

    public void acquire(String vendor) {
        if (vendor == null || vendor.isBlank()) throw new IllegalArgumentException("vendor must not be blank");
        Bucket bucket = buckets.computeIfAbsent(vendor, ignored -> new Bucket(capacity, System.nanoTime()));
        while (true) {
            long waitNanos;
            synchronized (bucket) {
                long now = System.nanoTime();
                double elapsed = Math.max(0, now - bucket.lastRefillNanos) / 1_000_000_000d;
                bucket.tokens = Math.min(capacity, bucket.tokens + elapsed * refillPerSecond);
                bucket.lastRefillNanos = now;
                if (bucket.tokens >= 1d) {
                    bucket.tokens -= 1d;
                    return;
                }
                waitNanos = (long) Math.ceil((1d - bucket.tokens) / refillPerSecond * 1_000_000_000d);
            }
            LockSupport.parkNanos(Math.max(1L, waitNanos));
            if (Thread.currentThread().isInterrupted()) {
                throw new IllegalStateException("Interrupted while waiting for vendor rate-limit token");
            }
        }
    }

    private static final class Bucket {
        private double tokens;
        private long lastRefillNanos;
        private Bucket(double tokens, long lastRefillNanos) {
            this.tokens = tokens;
            this.lastRefillNanos = lastRefillNanos;
        }
    }
}
