package com.domesly.supplierwebhook.service.enrichment;

import com.domesly.supplierwebhook.config.EnrichmentProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class WebhookEnrichmentService {
    private static final Logger log = LoggerFactory.getLogger(WebhookEnrichmentService.class);

    private final SupplierApiClient supplierApiClient;
    private final LogisticsApiClient logisticsApiClient;
    private final LogisticsXmlParser xmlParser;
    private final ObjectMapper objectMapper;
    private final Executor enrichmentExecutor;
    private final EnrichmentProperties enrichmentProperties;

    public WebhookEnrichmentService(
            SupplierApiClient supplierApiClient,
            LogisticsApiClient logisticsApiClient,
            LogisticsXmlParser xmlParser,
            ObjectMapper objectMapper,
            @Qualifier("enrichmentExecutor") Executor enrichmentExecutor,
            EnrichmentProperties enrichmentProperties) {
        this.supplierApiClient = supplierApiClient;
        this.logisticsApiClient = logisticsApiClient;
        this.xmlParser = xmlParser;
        this.objectMapper = objectMapper;
        this.enrichmentExecutor = enrichmentExecutor;
        this.enrichmentProperties = enrichmentProperties;
    }

    public EnrichmentResult enrichParallel(
            String tenantId,
            String eventId,
            String payload,
            boolean supplierAlreadyEnriched,
            boolean logisticsAlreadyEnriched) {
        EnrichmentTargets targets = extractTargets(payload);

        boolean fetchSupplier = targets.supplierId().isPresent() && !supplierAlreadyEnriched;
        boolean fetchLogistics = targets.shipmentId().isPresent() && !logisticsAlreadyEnriched;

        if (!fetchSupplier && !fetchLogistics) {
            return new EnrichmentResult(false, null, null, null, false, null, null, null);
        }

        CompletableFuture<CallOutcome<SupplierProfile>> supplierFuture = fetchSupplier
                ? CompletableFuture.supplyAsync(
                        () -> fetchSupplierOutcome(tenantId, eventId, targets.supplierId().get()),
                        enrichmentExecutor)
                : null;

        CompletableFuture<CallOutcome<LogisticsShipmentInfo>> logisticsFuture = fetchLogistics
                ? CompletableFuture.supplyAsync(
                        () -> fetchLogisticsOutcome(tenantId, eventId, targets.shipmentId().get()),
                        enrichmentExecutor)
                : null;

        List<CompletableFuture<?>> activeFutures = new ArrayList<>(2);
        if (supplierFuture != null) activeFutures.add(supplierFuture);
        if (logisticsFuture != null) activeFutures.add(logisticsFuture);

        long timeoutMs = enrichmentProperties.getOverallTimeoutMs();
        boolean timedOut = false;
        try {
            CompletableFuture.allOf(activeFutures.toArray(CompletableFuture[]::new))
                    .get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            timedOut = true;
            log.warn("Parallel enrichment timed out after {}ms for event {} (tenant={})",
                    timeoutMs, eventId, tenantId);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Parallel enrichment interrupted for event {} (tenant={})", eventId, tenantId);
        } catch (ExecutionException ex) {
            // Individual task failures are captured inside CallOutcome.
            log.debug("Parallel enrichment completed with task error for event {}", eventId);
        }

        CallOutcome<SupplierProfile> supplierOutcome = resolveOutcome(
                supplierFuture, timedOut, "Supplier enrichment timed out after " + timeoutMs + "ms");
        CallOutcome<LogisticsShipmentInfo> logisticsOutcome = resolveOutcome(
                logisticsFuture, timedOut, "Logistics enrichment timed out after " + timeoutMs + "ms");

        return new EnrichmentResult(
                fetchSupplier,
                supplierOutcome != null ? supplierOutcome.value() : null,
                supplierOutcome != null ? supplierOutcome.json() : null,
                supplierOutcome != null ? supplierOutcome.error() : null,
                fetchLogistics,
                logisticsOutcome != null ? logisticsOutcome.value() : null,
                logisticsOutcome != null ? logisticsOutcome.json() : null,
                logisticsOutcome != null ? logisticsOutcome.error() : null
        );
    }

    private CallOutcome<SupplierProfile> fetchSupplierOutcome(String tenantId, String eventId, String supplierId) {
        try {
            SupplierProfile profile = supplierApiClient.fetchSupplier(supplierId);
            String json = serialize(profile);
            log.info("Enriched event {} (tenant={}) with supplier {}", eventId, tenantId, profile.supplierId());
            return CallOutcome.success(profile, json);
        } catch (RuntimeException ex) {
            log.warn("Supplier enrichment failed for event {} (tenant={}, supplierId={}): {}",
                    eventId, tenantId, supplierId, ex.getMessage());
            return CallOutcome.failure(ex.getMessage());
        }
    }

    private CallOutcome<LogisticsShipmentInfo> fetchLogisticsOutcome(String tenantId, String eventId, String shipmentId) {
        try {
            LogisticsShipmentInfo info = logisticsApiClient.fetchShipment(shipmentId);
            String json = serialize(info);
            log.info("Enriched event {} (tenant={}) with shipment {}", eventId, tenantId, info.shipmentId());
            return CallOutcome.success(info, json);
        } catch (RuntimeException ex) {
            log.warn("Logistics enrichment failed for event {} (tenant={}, shipmentId={}): {}",
                    eventId, tenantId, shipmentId, ex.getMessage());
            return CallOutcome.failure(ex.getMessage());
        }
    }

    private <T> CallOutcome<T> resolveOutcome(
            CompletableFuture<CallOutcome<T>> future,
            boolean timedOut,
            String timeoutMessage) {
        if (future == null) {
            return null;
        }
        if (future.isDone() && !future.isCancelled()) {
            try {
                return future.getNow(null);
            } catch (Exception ex) {
                return CallOutcome.failure(ex.getMessage());
            }
        }
        future.cancel(true);
        return CallOutcome.failure(timedOut ? timeoutMessage : "Enrichment task did not complete");
    }

    EnrichmentTargets extractTargets(String payload) {
        if (payload == null) {
            return new EnrichmentTargets(Optional.empty(), Optional.empty());
        }
        String trimmed = payload.trim();
        if (trimmed.startsWith("{")) {
            return extractFromJson(trimmed);
        }
        if (trimmed.startsWith("<")) {
            return extractFromXml(trimmed);
        }
        return new EnrichmentTargets(Optional.empty(), Optional.empty());
    }

    private EnrichmentTargets extractFromJson(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            Optional<String> supplierId = extractJsonId(root, "supplierId", "supplier_id");
            Optional<String> shipmentId = extractJsonId(root, "shipmentId", "shipment_id");
            return new EnrichmentTargets(supplierId, shipmentId);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Webhook payload is not valid JSON", ex);
        }
    }

    private Optional<String> extractJsonId(JsonNode root, String camelKey, String snakeKey) {
        JsonNode node = root.has(camelKey) ? root.get(camelKey) : root.get(snakeKey);
        if (node == null || node.isNull()) {
            return Optional.empty();
        }
        if (!node.isTextual() || node.asText().isBlank()) {
            throw new IllegalArgumentException("Webhook payload contains an invalid " + camelKey);
        }
        return Optional.of(node.asText().trim());
    }

    private EnrichmentTargets extractFromXml(String xml) {
        Document document = xmlParser.parseSecureDocument(xml);
        Element root = document.getDocumentElement();
        Optional<String> supplierId = Optional.ofNullable(LogisticsXmlParser.optionalText(root, "supplierId"));
        Optional<String> shipmentId = Optional.ofNullable(LogisticsXmlParser.optionalText(root, "shipmentId"));
        return new EnrichmentTargets(supplierId, shipmentId);
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Unable to serialize enrichment data", ex);
        }
    }

    private record CallOutcome<T>(T value, String json, String error) {
        static <T> CallOutcome<T> success(T value, String json) {
            return new CallOutcome<>(value, json, null);
        }

        static <T> CallOutcome<T> failure(String error) {
            return new CallOutcome<>(null, null, error == null ? "Unknown enrichment error" : error);
        }
    }

    record EnrichmentTargets(Optional<String> supplierId, Optional<String> shipmentId) {}
}
