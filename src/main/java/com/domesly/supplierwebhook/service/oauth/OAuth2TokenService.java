package com.domesly.supplierwebhook.service.oauth;

import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

@Service
public class OAuth2TokenService {
    private static final Logger log = LoggerFactory.getLogger(OAuth2TokenService.class);

    private final OAuth2TokenClient tokenClient;
    private final OAuth2ClientProperties properties;
    private final Clock clock;
    private final ReentrantLock refreshLock = new ReentrantLock();
    private final AtomicReference<CachedToken> cachedToken = new AtomicReference<>();
    private final AtomicLong lastFetchLatencyMs = new AtomicLong(0);

    public OAuth2TokenService(
            OAuth2TokenClient tokenClient,
            OAuth2ClientProperties properties,
            Clock clock) {
        this.tokenClient = tokenClient;
        this.properties = properties;
        this.clock = clock;
    }

    public String getAccessToken() {
        Instant now = clock.instant();
        CachedToken current = cachedToken.get();
        if (current != null && !needsRefresh(current, now)) {
            return current.accessToken();
        }

        refreshLock.lock();
        try {
            now = clock.instant();
            current = cachedToken.get();
            if (current != null && !needsRefresh(current, now)) {
                return current.accessToken();
            }
            return fetchAndCacheToken().accessToken();
        } finally {
            refreshLock.unlock();
        }
    }

    public String refreshAfterUnauthorized(String rejectedToken) {
        refreshLock.lock();
        try {
            Instant now = clock.instant();
            CachedToken current = cachedToken.get();
            if (current != null
                    && !current.accessToken().equals(rejectedToken)
                    && !isExpired(current, now)) {
                // Another concurrent caller already refreshed the token after the 401 occurred.
                return current.accessToken();
            }
            log.info("Refreshing OAuth2 access token after HTTP 401 rejection");
            cachedToken.set(null);
            return fetchAndCacheToken().accessToken();
        } finally {
            refreshLock.unlock();
        }
    }

    public void invalidate() {
        refreshLock.lock();
        try {
            cachedToken.set(null);
        } finally {
            refreshLock.unlock();
        }
    }

    public TokenMetadata getTokenMetadata() {
        CachedToken current = cachedToken.get();
        if (current == null) {
            return new TokenMetadata(false, null, null, null, lastFetchLatencyMs.get());
        }
        return new TokenMetadata(
                true,
                current.issuedAt(),
                current.expiresAt(),
                current.refreshAt(),
                lastFetchLatencyMs.get()
        );
    }

    private CachedToken fetchAndCacheToken() {
        Instant startedAt = clock.instant();
        OAuth2TokenResponse response = tokenClient.fetchClientCredentialsToken();
        Instant completedAt = clock.instant();

        long fetchLatencyMs = Math.max(0L, Duration.between(startedAt, completedAt).toMillis());
        lastFetchLatencyMs.set(fetchLatencyMs);

        Duration lifetime = Duration.ofSeconds(response.expiresIn());
        Instant expiresAt = completedAt.plus(lifetime);
        long leadMillis = computeAdaptiveRefreshLeadMillis(lifetime, fetchLatencyMs);
        Instant refreshAt = expiresAt.minusMillis(leadMillis);

        CachedToken updated = new CachedToken(response.accessToken(), completedAt, expiresAt, refreshAt);
        cachedToken.set(updated);

        log.info("Acquired OAuth2 access token (expiresIn={}s, adaptiveLeadMs={}, fetchLatencyMs={})",
                response.expiresIn(), leadMillis, fetchLatencyMs);
        return updated;
    }

    private boolean needsRefresh(CachedToken token, Instant now) {
        return !now.isBefore(token.refreshAt());
    }

    private boolean isExpired(CachedToken token, Instant now) {
        return !now.isBefore(token.expiresAt());
    }

    long computeAdaptiveRefreshLeadMillis(Duration lifetime, long observedFetchLatencyMs) {
        long totalMs = lifetime.toMillis();
        if (totalMs <= 1000L) {
            return totalMs / 2L;
        }

        double ratio = Math.max(0.05, Math.min(0.50, properties.getRefreshRatio()));
        long proportionalLead = Math.round(totalMs * ratio);
        long minLead = Math.min(properties.getMinRefreshSkewSeconds() * 1000L, totalMs / 2L);
        long maxLead = Math.max(minLead, properties.getMaxRefreshSkewSeconds() * 1000L);

        long clampedLead = Math.max(minLead, Math.min(maxLead, proportionalLead));
        long latencyBuffer = Math.min(observedFetchLatencyMs, totalMs / 4L);
        long adaptiveLead = clampedLead + latencyBuffer;

        // Never refresh earlier than half the token's lifetime so short-lived tokens remain cacheable.
        return Math.min(adaptiveLead, totalMs / 2L);
    }

    private record CachedToken(
            String accessToken,
            Instant issuedAt,
            Instant expiresAt,
            Instant refreshAt
    ) {}

    public record TokenMetadata(
            boolean cached,
            Instant issuedAt,
            Instant expiresAt,
            Instant refreshAt,
            long lastFetchLatencyMs
    ) {}
}
