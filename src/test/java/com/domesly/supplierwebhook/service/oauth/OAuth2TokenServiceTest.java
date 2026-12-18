package com.domesly.supplierwebhook.service.oauth;

import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OAuth2TokenServiceTest {

    @Mock
    private OAuth2TokenClient tokenClient;

    private MutableClock clock;
    private OAuth2ClientProperties properties;
    private OAuth2TokenService tokenService;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        properties = new OAuth2ClientProperties();
        properties.setRefreshRatio(0.20);
        properties.setMinRefreshSkewSeconds(5);
        properties.setMaxRefreshSkewSeconds(60);
        tokenService = new OAuth2TokenService(tokenClient, properties, clock);
    }

    @Test
    void acquiresAndCachesTokenUntilAdaptiveRefreshWindow() {
        when(tokenClient.fetchClientCredentialsToken())
                .thenReturn(new OAuth2TokenResponse("tok-1", "Bearer", 100, "webhooks.sync"))
                .thenReturn(new OAuth2TokenResponse("tok-2", "Bearer", 100, "webhooks.sync"));

        assertThat(tokenService.getAccessToken()).isEqualTo("tok-1");
        clock.advanceSeconds(79);
        assertThat(tokenService.getAccessToken()).isEqualTo("tok-1");
        verify(tokenClient, times(1)).fetchClientCredentialsToken();

        // 20% of 100s = 20s adaptive lead -> refreshAt = T+80s.
        clock.advanceSeconds(1);
        assertThat(tokenService.getAccessToken()).isEqualTo("tok-2");
        verify(tokenClient, times(2)).fetchClientCredentialsToken();
    }

    @Test
    void adaptiveRefreshIncorporatesObservedFetchLatency() {
        when(tokenClient.fetchClientCredentialsToken()).thenAnswer(inv -> {
            // Simulate a slow 5-second token endpoint response.
            clock.advanceSeconds(5);
            return new OAuth2TokenResponse("tok-slow", "Bearer", 100, "webhooks.sync");
        });

        assertThat(tokenService.getAccessToken()).isEqualTo("tok-slow");
        OAuth2TokenService.TokenMetadata metadata = tokenService.getTokenMetadata();

        assertThat(metadata.cached()).isTrue();
        assertThat(metadata.lastFetchLatencyMs()).isEqualTo(5000L);
        // Base 20s + 5s observed latency = 25s lead before expiry.
        assertThat(metadata.refreshAt()).isEqualTo(metadata.expiresAt().minusSeconds(25));
    }

    @Test
    void shortLivedTokenNeverRefreshesBeforeHalfItsLifetime() {
        when(tokenClient.fetchClientCredentialsToken())
                .thenReturn(new OAuth2TokenResponse("short-1", "Bearer", 4, "webhooks.sync"))
                .thenReturn(new OAuth2TokenResponse("short-2", "Bearer", 4, "webhooks.sync"));

        assertThat(tokenService.getAccessToken()).isEqualTo("short-1");
        clock.advanceSeconds(1);
        assertThat(tokenService.getAccessToken()).isEqualTo("short-1");
        verify(tokenClient, times(1)).fetchClientCredentialsToken();

        clock.advanceSeconds(1);
        assertThat(tokenService.getAccessToken()).isEqualTo("short-2");
        verify(tokenClient, times(2)).fetchClientCredentialsToken();
    }

    @Test
    void refreshAfterUnauthorizedAvoidsDuplicateFetchWhenAlreadyRotated() {
        when(tokenClient.fetchClientCredentialsToken())
                .thenReturn(new OAuth2TokenResponse("tok-1", "Bearer", 300, "webhooks.sync"))
                .thenReturn(new OAuth2TokenResponse("tok-2", "Bearer", 300, "webhooks.sync"));

        String first = tokenService.getAccessToken();
        assertThat(first).isEqualTo("tok-1");

        String rotated = tokenService.refreshAfterUnauthorized("tok-1");
        assertThat(rotated).isEqualTo("tok-2");

        // Another caller whose in-flight request failed with the older "tok-1" reuses "tok-2".
        String reused = tokenService.refreshAfterUnauthorized("tok-1");
        assertThat(reused).isEqualTo("tok-2");
        verify(tokenClient, times(2)).fetchClientCredentialsToken();
    }

    @Test
    void concurrentCallersShareSingleTokenFetch() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        when(tokenClient.fetchClientCredentialsToken()).thenAnswer(inv -> {
            int n = calls.incrementAndGet();
            return new OAuth2TokenResponse("concurrent-" + n, "Bearer", 300, "webhooks.sync");
        });

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                startGate.await();
                return tokenService.getAccessToken();
            }));
        }
        startGate.countDown();

        for (Future<String> future : futures) {
            assertThat(future.get()).isEqualTo("concurrent-1");
        }
        pool.shutdown();
        verify(tokenClient, times(1)).fetchClientCredentialsToken();
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void advanceSeconds(long seconds) {
            this.current = this.current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
