package com.domesly.supplierwebhook.service.enrichment;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenBucketRateLimiterTest {
    @Test
    void appliesIndependentBucketsPerVendorAndRefillsTokens() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(2, 100);
        limiter.acquire("supplier");
        limiter.acquire("supplier");
        long started = System.nanoTime();
        limiter.acquire("supplier");
        long waitedMillis = (System.nanoTime() - started) / 1_000_000;
        assertThat(waitedMillis).isGreaterThanOrEqualTo(5);

        // The logistics vendor has its own full bucket and is not blocked by supplier traffic.
        long logisticsStarted = System.nanoTime();
        limiter.acquire("logistics");
        assertThat((System.nanoTime() - logisticsStarted) / 1_000_000).isLessThan(50);
    }
}
