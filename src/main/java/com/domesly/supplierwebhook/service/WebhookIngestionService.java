package com.domesly.supplierwebhook.service;

import com.domesly.supplierwebhook.config.TenantProperties;
import com.domesly.supplierwebhook.domain.WebhookEvent;
import com.domesly.supplierwebhook.repository.WebhookEventRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class WebhookIngestionService {
    private final TenantProperties tenantProperties;
    private final HmacVerifier hmacVerifier;
    private final WebhookEventRepository repository;
    private final TenantRateLimiter rateLimiter;
    private final TransactionTemplate requiresNewTx;

    public WebhookIngestionService(
            TenantProperties tenantProperties,
            HmacVerifier hmacVerifier,
            WebhookEventRepository repository,
            TenantRateLimiter rateLimiter,
            PlatformTransactionManager transactionManager) {
        this.tenantProperties = tenantProperties;
        this.hmacVerifier = hmacVerifier;
        this.repository = repository;
        this.rateLimiter = rateLimiter;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Result ingest(String tenantId, String eventId, String signature, String rawBody) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("X-Event-Id header must not be blank");
        }

        String secret = tenantProperties.getTenantSecrets() == null ? null :
                tenantProperties.getTenantSecrets().get(tenantId);
        if (secret == null) {
            return new Result("UNKNOWN_TENANT", false);
        }
        if (!hmacVerifier.isValid(rawBody, signature, secret)) {
            return new Result("INVALID_SIGNATURE", false);
        }

        // Replayed events are acknowledged as duplicates without consuming the tenant's ingress quota.
        if (repository.findByTenantIdAndEventId(tenantId, eventId).isPresent()) {
            return new Result("DUPLICATE", true);
        }

        if (!rateLimiter.allow(tenantId)) {
            return new Result("RATE_LIMITED", false);
        }

        try {
            requiresNewTx.executeWithoutResult(status ->
                    repository.saveAndFlush(new WebhookEvent(tenantId, eventId, rawBody)));
            return new Result("ACCEPTED", false);
        } catch (DataIntegrityViolationException race) {
            // Isolated REQUIRES_NEW transaction prevents Hibernate rollback-only contamination on concurrent duplicates.
            return new Result("DUPLICATE", true);
        }
    }

    public record Result(String status, boolean duplicate) {}
}
