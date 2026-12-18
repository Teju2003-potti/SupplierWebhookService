package com.domesly.supplierwebhook.config;

import com.domesly.supplierwebhook.domain.RateLimitBucket;
import com.domesly.supplierwebhook.repository.RateLimitBucketRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Component
public class RateLimitBucketInitializer {
    private final TenantProperties tenantProperties;
    private final RateLimitBucketRepository repository;

    public RateLimitBucketInitializer(TenantProperties tenantProperties,
                                      RateLimitBucketRepository repository) {
        this.tenantProperties = tenantProperties;
        this.repository = repository;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void initializeBuckets() {
        if (tenantProperties.getTenantSecrets() == null) return;
        tenantProperties.getTenantSecrets().keySet().forEach(tenantId ->
                repository.findByTenantId(tenantId).orElseGet(() ->
                        repository.save(new RateLimitBucket(tenantId, Instant.now()))));
    }
}
