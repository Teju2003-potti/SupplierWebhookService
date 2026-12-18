package com.domesly.supplierwebhook.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "webhook_events",
       uniqueConstraints = @UniqueConstraint(name = "uk_tenant_event", columnNames = {"tenant_id", "event_id"}))
public class WebhookEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "event_id", nullable = false, length = 200)
    private String eventId;

    @Column(nullable = false, length = 40)
    private String status;

    @Lob
    @Column(nullable = false)
    private String payload;

    @Column(nullable = false)
    private Instant receivedAt;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private int maxAttempts;

    private Instant nextRetryAt;

    private Instant processingStartedAt;

    @Column(length = 1000)
    private String lastError;

    private Instant processedAt;

    @Column(name = "supplier_id", length = 120)
    private String supplierId;

    @Column(name = "supplier_name", length = 200)
    private String supplierName;

    @Column(name = "supplier_status", length = 60)
    private String supplierStatus;

    @Lob
    @Column(name = "supplier_enrichment_json")
    private String supplierEnrichmentJson;

    @Column(name = "enrichment_status", length = 40)
    private String enrichmentStatus;

    @Column(name = "shipment_id", length = 120)
    private String shipmentId;

    @Column(name = "logistics_carrier", length = 120)
    private String logisticsCarrier;

    @Column(name = "logistics_status", length = 60)
    private String logisticsStatus;

    @Column(name = "logistics_tracking_number", length = 120)
    private String logisticsTrackingNumber;

    @Lob
    @Column(name = "logistics_enrichment_json")
    private String logisticsEnrichmentJson;

    protected WebhookEvent() {}

    public WebhookEvent(String tenantId, String eventId, String payload) {
        this.tenantId = tenantId;
        this.eventId = eventId;
        this.payload = payload;
        this.status = "RECEIVED";
        this.receivedAt = Instant.now();
        this.attempts = 0;
        this.maxAttempts = 3;
    }

    public void markProcessing() {
        markProcessing(Instant.now());
    }

    public void markProcessing(Instant now) {
        this.status = "PROCESSING";
        this.processingStartedAt = now;
        this.nextRetryAt = null;
    }

    public void markSucceeded() {
        this.status = "PROCESSED";
        this.processedAt = Instant.now();
        this.processingStartedAt = null;
        this.nextRetryAt = null;
        this.lastError = null;
    }

    public void recordFailure(String error, Instant now) {
        this.attempts++;
        this.processingStartedAt = null;
        this.lastError = error == null ? "Unknown processing error" : error.substring(0, Math.min(error.length(), 1000));
        if (this.attempts >= this.maxAttempts) {
            this.status = "DEAD_LETTER";
            this.nextRetryAt = null;
        } else {
            this.status = "RETRY_SCHEDULED";
            long delaySeconds = (long) Math.pow(2, this.attempts);
            this.nextRetryAt = now.plusSeconds(delaySeconds);
        }
    }

    public void recordSupplierEnrichment(
            String supplierId,
            String supplierName,
            String supplierStatus,
            String supplierEnrichmentJson) {
        this.supplierId = supplierId;
        this.supplierName = supplierName;
        this.supplierStatus = supplierStatus;
        this.supplierEnrichmentJson = supplierEnrichmentJson;
        this.enrichmentStatus = "ENRICHED";
    }

    public void markEnrichmentFailed() {
        this.enrichmentStatus = "FAILED";
    }

    public void recordLogisticsEnrichment(
            String shipmentId,
            String logisticsCarrier,
            String logisticsStatus,
            String logisticsTrackingNumber,
            String logisticsEnrichmentJson) {
        this.shipmentId = shipmentId;
        this.logisticsCarrier = logisticsCarrier;
        this.logisticsStatus = logisticsStatus;
        this.logisticsTrackingNumber = logisticsTrackingNumber;
        this.logisticsEnrichmentJson = logisticsEnrichmentJson;
        this.enrichmentStatus = "ENRICHED";
    }

    public void markPartialEnrichmentFailure() {
        this.enrichmentStatus = "PARTIAL_FAILURE";
    }

    public Long getId() { return id; }
    public String getTenantId() { return tenantId; }
    public String getEventId() { return eventId; }
    public String getStatus() { return status; }
    public String getPayload() { return payload; }
    public Instant getReceivedAt() { return receivedAt; }
    public int getAttempts() { return attempts; }
    public int getMaxAttempts() { return maxAttempts; }
    public Instant getNextRetryAt() { return nextRetryAt; }
    public Instant getProcessingStartedAt() { return processingStartedAt; }
    public String getLastError() { return lastError; }
    public Instant getProcessedAt() { return processedAt; }
    public String getSupplierId() { return supplierId; }
    public String getSupplierName() { return supplierName; }
    public String getSupplierStatus() { return supplierStatus; }
    public String getSupplierEnrichmentJson() { return supplierEnrichmentJson; }
    public String getEnrichmentStatus() { return enrichmentStatus; }
    public String getShipmentId() { return shipmentId; }
    public String getLogisticsCarrier() { return logisticsCarrier; }
    public String getLogisticsStatus() { return logisticsStatus; }
    public String getLogisticsTrackingNumber() { return logisticsTrackingNumber; }
    public String getLogisticsEnrichmentJson() { return logisticsEnrichmentJson; }
}
