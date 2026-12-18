package com.domesly.supplierwebhook.api;

import com.domesly.supplierwebhook.config.TenantProperties;
import com.domesly.supplierwebhook.domain.WebhookEvent;
import com.domesly.supplierwebhook.repository.WebhookEventRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/webhooks")
public class WebhookEventQueryController {
    private final WebhookEventRepository repository;
    private final TenantProperties tenantProperties;

    public WebhookEventQueryController(WebhookEventRepository repository, TenantProperties tenantProperties) {
        this.repository = repository;
        this.tenantProperties = tenantProperties;
    }

    @GetMapping("/{tenantId}/events")
    public ResponseEntity<List<EventView>> listEvents(@PathVariable String tenantId) {
        if (!isConfiguredTenant(tenantId)) {
            return ResponseEntity.notFound().build();
        }
        List<EventView> events = repository.findByTenantIdOrderByReceivedAtDesc(tenantId)
                .stream().map(EventView::from).toList();
        return ResponseEntity.ok(events);
    }

    @GetMapping("/{tenantId}/dead-letter")
    public ResponseEntity<List<EventView>> listDeadLetters(@PathVariable String tenantId) {
        if (!isConfiguredTenant(tenantId)) {
            return ResponseEntity.notFound().build();
        }
        List<EventView> events = repository.findByTenantIdAndStatusOrderByReceivedAtDesc(tenantId, "DEAD_LETTER")
                .stream().map(EventView::from).toList();
        return ResponseEntity.ok(events);
    }

    @GetMapping("/{tenantId}/events/{eventId}")
    public ResponseEntity<EventView> getEvent(@PathVariable String tenantId, @PathVariable String eventId) {
        if (!isConfiguredTenant(tenantId)) {
            return ResponseEntity.notFound().build();
        }
        return repository.findByTenantIdAndEventId(tenantId, eventId)
                .map(EventView::from)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private boolean isConfiguredTenant(String tenantId) {
        return tenantId != null
                && tenantProperties.getTenantSecrets() != null
                && tenantProperties.getTenantSecrets().containsKey(tenantId);
    }

    public record EventView(
            String tenantId,
            String eventId,
            String status,
            int attempts,
            int maxAttempts,
            Instant receivedAt,
            Instant nextRetryAt,
            String lastError,
            Instant processedAt,
            String supplierId,
            String supplierName,
            String supplierStatus,
            String shipmentId,
            String logisticsCarrier,
            String logisticsStatus,
            String logisticsTrackingNumber,
            String enrichmentStatus
    ) {
        static EventView from(WebhookEvent event) {
            return new EventView(event.getTenantId(), event.getEventId(), event.getStatus(),
                    event.getAttempts(), event.getMaxAttempts(), event.getReceivedAt(),
                    event.getNextRetryAt(), event.getLastError(), event.getProcessedAt(),
                    event.getSupplierId(), event.getSupplierName(), event.getSupplierStatus(),
                    event.getShipmentId(), event.getLogisticsCarrier(), event.getLogisticsStatus(),
                    event.getLogisticsTrackingNumber(), event.getEnrichmentStatus());
        }
    }
}
