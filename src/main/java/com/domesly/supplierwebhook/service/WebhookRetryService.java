package com.domesly.supplierwebhook.service;

import com.domesly.supplierwebhook.config.EnrichmentProperties;
import com.domesly.supplierwebhook.domain.WebhookEvent;
import com.domesly.supplierwebhook.repository.WebhookEventRepository;
import com.domesly.supplierwebhook.service.enrichment.EnrichmentResult;
import com.domesly.supplierwebhook.service.enrichment.WebhookEnrichmentService;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;

@Service
public class WebhookRetryService {
    private final WebhookEventRepository repository;
    private final WebhookEnrichmentService enrichmentService;
    private final EnrichmentProperties enrichmentProperties;
    private final TransactionTemplate transactionTemplate;

    public WebhookRetryService(
            WebhookEventRepository repository,
            WebhookEnrichmentService enrichmentService,
            EnrichmentProperties enrichmentProperties,
            TransactionTemplate transactionTemplate) {
        this.repository = repository;
        this.enrichmentService = enrichmentService;
        this.enrichmentProperties = enrichmentProperties;
        this.transactionTemplate = transactionTemplate;
    }

    /*
     * Runs without an outer @Transactional boundary so database locks and connections
     * are never held open while waiting on external HTTP calls.
     */
    @Scheduled(fixedDelayString = "${app.retry.poll-interval-ms:5000}")
    public void processDueEvents() {
        List<ClaimedEvent> claimed = claimDueEvents();
        for (ClaimedEvent event : claimed) {
            ProcessingOutcome outcome = executeOutsideTransaction(event);
            recordOutcome(event.id(), outcome);
        }
    }

    private List<ClaimedEvent> claimDueEvents() {
        List<ClaimedEvent> claimed = transactionTemplate.execute(status -> {
            Instant now = Instant.now();
            Instant staleBefore = now.minusSeconds(enrichmentProperties.getStaleProcessingTimeoutSeconds());
            List<WebhookEvent> due = repository.findDueEventsForUpdate(
                    now,
                    staleBefore,
                    PageRequest.of(0, enrichmentProperties.getBatchSize())
            );
            for (WebhookEvent event : due) {
                event.markProcessing(now);
            }
            repository.saveAll(due);
            return due.stream()
                    .map(e -> new ClaimedEvent(
                            e.getId(),
                            e.getTenantId(),
                            e.getEventId(),
                            e.getPayload(),
                            e.getSupplierEnrichmentJson() != null,
                            e.getLogisticsEnrichmentJson() != null
                    ))
                    .toList();
        });
        return claimed != null ? claimed : List.of();
    }

    private ProcessingOutcome executeOutsideTransaction(ClaimedEvent event) {
        try {
            if (event.payload().contains("\"simulateFailure\":true")) {
                return new ProcessingOutcome(null, "Simulated downstream service failure", false);
            }
            EnrichmentResult result = enrichmentService.enrichParallel(
                    event.tenantId(),
                    event.eventId(),
                    event.payload(),
                    event.supplierAlreadyEnriched(),
                    event.logisticsAlreadyEnriched()
            );
            if (result.hasAnyFailure()) {
                return new ProcessingOutcome(result, result.combinedErrorMessage(), true);
            }
            return new ProcessingOutcome(result, null, false);
        } catch (RuntimeException ex) {
            return new ProcessingOutcome(null, ex.getMessage(), true);
        }
    }

    private void recordOutcome(Long eventId, ProcessingOutcome outcome) {
        transactionTemplate.executeWithoutResult(status -> {
            WebhookEvent event = repository.findById(eventId).orElse(null);
            if (event == null) {
                return;
            }

            EnrichmentResult result = outcome.enrichmentResult();
            if (result != null) {
                if (result.supplierProfile() != null) {
                    event.recordSupplierEnrichment(
                            result.supplierProfile().supplierId(),
                            result.supplierProfile().name(),
                            result.supplierProfile().status(),
                            result.supplierJson()
                    );
                }
                if (result.logisticsInfo() != null) {
                    event.recordLogisticsEnrichment(
                            result.logisticsInfo().shipmentId(),
                            result.logisticsInfo().carrier(),
                            result.logisticsInfo().status(),
                            result.logisticsInfo().trackingNumber(),
                            result.logisticsJson()
                    );
                }
            }

            if (outcome.errorMessage() != null) {
                if (outcome.enrichmentFailure()) {
                    boolean hasPartialSuccess = event.getSupplierEnrichmentJson() != null
                            || event.getLogisticsEnrichmentJson() != null;
                    if (hasPartialSuccess) {
                        event.markPartialEnrichmentFailure();
                    } else {
                        event.markEnrichmentFailed();
                    }
                }
                event.recordFailure(outcome.errorMessage(), Instant.now());
            } else {
                event.markSucceeded();
            }

            repository.save(event);
        });
    }

    private record ClaimedEvent(
            Long id,
            String tenantId,
            String eventId,
            String payload,
            boolean supplierAlreadyEnriched,
            boolean logisticsAlreadyEnriched
    ) {}

    private record ProcessingOutcome(
            EnrichmentResult enrichmentResult,
            String errorMessage,
            boolean enrichmentFailure
    ) {}
}
