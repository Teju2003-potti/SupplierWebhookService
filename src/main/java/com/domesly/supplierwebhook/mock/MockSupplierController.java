package com.domesly.supplierwebhook.mock;

import com.domesly.supplierwebhook.service.enrichment.SupplierProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Map;

/**
 * SIMULATED Supplier JSON API endpoint for local development and demo runs
 * when real external supplier APIs are unavailable.
 * Disabled unless {@code app.supplier-api.mock.enabled=true}.
 */
@RestController
@RequestMapping("/mock/suppliers")
@ConditionalOnProperty(name = "app.supplier-api.mock.enabled", havingValue = "true")
public class MockSupplierController {
    private static final Logger log = LoggerFactory.getLogger(MockSupplierController.class);

    private static final Map<String, SupplierProfile> SIMULATED_SUPPLIERS = Map.of(
            "SUP-100", new SupplierProfile(
                    "SUP-100",
                    "Acme Global Components",
                    "ACTIVE",
                    "US",
                    "PREFERRED",
                    5,
                    "ops@acme-components.example",
                    Instant.parse("2026-01-15T10:00:00Z")
            ),
            "SUP-200", new SupplierProfile(
                    "SUP-200",
                    "Nordic Freight Supply",
                    "ACTIVE",
                    "DE",
                    "STANDARD",
                    9,
                    "dispatch@nordic-supply.example",
                    Instant.parse("2026-01-20T08:30:00Z")
            ),
            "SUP-DEMO", new SupplierProfile(
                    "SUP-DEMO",
                    "Domesly Demo Supplier",
                    "ACTIVE",
                    "US",
                    "TIER_1",
                    3,
                    "webhooks@demo-supplier.example",
                    Instant.parse("2026-02-01T12:00:00Z")
            )
    );

    @GetMapping(value = "/{supplierId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> getSupplier(
            @PathVariable String supplierId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.substring(7).isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "unauthorized"));
        }

        if ("SUP-429".equals(supplierId)) {
            log.warn("Simulated supplier API returning 429 for {}", supplierId);
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, "3")
                    .body(Map.of("error", "rate_limited", "retryAfterSeconds", 3));
        }

        if ("SUP-ERROR".equals(supplierId)) {
            log.warn("Simulated supplier API returning 503 for {}", supplierId);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "simulated_upstream_unavailable"));
        }

        if ("SUP-BAD-JSON".equals(supplierId)) {
            log.warn("Simulated supplier API returning malformed JSON for {}", supplierId);
            return ResponseEntity.ok("{corrupt-supplier-json");
        }

        SupplierProfile profile = SIMULATED_SUPPLIERS.get(supplierId);
        if (profile == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "supplier_not_found", "supplierId", supplierId));
        }

        log.info("Simulated supplier API returning profile for {}", supplierId);
        return ResponseEntity.ok(profile);
    }
}
