package com.domesly.supplierwebhook.service;

import com.domesly.supplierwebhook.domain.RateLimitBucket;
import com.domesly.supplierwebhook.repository.RateLimitBucketRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;

@Service
public class TenantRateLimiter {
    private final RateLimitBucketRepository repository;
    private final TransactionTemplate requiresNewTx;
    private final int maxRequests;
    private final long windowSeconds;

    public TenantRateLimiter(
            RateLimitBucketRepository repository,
            PlatformTransactionManager transactionManager,
            @Value("${app.rate-limit.max-requests:10}") int maxRequests,
            @Value("${app.rate-limit.window-seconds:60}") long windowSeconds) {
        if (maxRequests < 1 || windowSeconds < 1) {
            throw new IllegalArgumentException("Rate-limit settings must be positive");
        }
        this.repository = repository;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.maxRequests = maxRequests;
        this.windowSeconds = windowSeconds;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean allow(String tenantId) {
        Optional<RateLimitBucket> existing = repository.findByTenantIdForUpdate(tenantId);
        RateLimitBucket bucket;
        if (existing.isPresent()) {
            bucket = existing.get();
        } else {
            ensureBucketExists(tenantId);
            bucket = repository.findByTenantIdForUpdate(tenantId)
                    .orElseThrow(() -> new IllegalStateException(
                            "Rate-limit bucket is missing for tenant: " + tenantId));
        }

        Instant now = Instant.now();
        if (!bucket.getWindowStart().plusSeconds(windowSeconds).isAfter(now)) {
            bucket.setWindowStart(now);
            bucket.setRequestCount(0);
        }

        if (bucket.getRequestCount() >= maxRequests) {
            return false;
        }

        bucket.setRequestCount(bucket.getRequestCount() + 1);
        repository.save(bucket);
        return true;
    }

    private void ensureBucketExists(String tenantId) {
        try {
            requiresNewTx.executeWithoutResult(status ->
                    repository.saveAndFlush(new RateLimitBucket(tenantId, Instant.now())));
        } catch (DataIntegrityViolationException ignored) {
            // Concurrent initializer already inserted the bucket row.
        }
    }
}
