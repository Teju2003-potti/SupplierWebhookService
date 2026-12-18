package com.domesly.supplierwebhook.mock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * SIMULATED Logistics XML API endpoint for local development and demo runs
 * when real external carrier/logistics APIs are unavailable.
 * Disabled unless {@code app.logistics-api.mock.enabled=true}.
 */
@RestController
@RequestMapping("/mock/logistics")
@ConditionalOnProperty(name = "app.logistics-api.mock.enabled", havingValue = "true")
public class MockLogisticsController {
    private static final Logger log = LoggerFactory.getLogger(MockLogisticsController.class);

    private static final Map<String, String> SIMULATED_SHIPMENTS_XML = Map.of(
            "SHP-100", """
                    <shipment>
                      <shipmentId>SHP-100</shipmentId>
                      <trackingNumber>TRK-99887766</trackingNumber>
                      <carrier>DHL Express</carrier>
                      <status>IN_TRANSIT</status>
                      <origin>Rotterdam, NL</origin>
                      <destination>Austin, US</destination>
                      <estimatedDelivery>2026-12-22T18:00:00Z</estimatedDelivery>
                    </shipment>
                    """,
            "SHP-200", """
                    <shipment>
                      <shipmentId>SHP-200</shipmentId>
                      <trackingNumber>TRK-55443322</trackingNumber>
                      <carrier>FedEx Freight</carrier>
                      <status>DELIVERED</status>
                      <origin>Hamburg, DE</origin>
                      <destination>Chicago, US</destination>
                      <estimatedDelivery>2026-12-17T14:30:00Z</estimatedDelivery>
                    </shipment>
                    """,
            "SHP-DEMO", """
                    <shipment>
                      <shipmentId>SHP-DEMO</shipmentId>
                      <trackingNumber>TRK-11223344</trackingNumber>
                      <carrier>UPS Supply Chain</carrier>
                      <status>DISPATCHED</status>
                      <origin>Shenzhen, CN</origin>
                      <destination>Seattle, US</destination>
                      <estimatedDelivery>2026-12-24T09:00:00Z</estimatedDelivery>
                    </shipment>
                    """
    );

    @GetMapping(value = "/{shipmentId}", produces = MediaType.APPLICATION_XML_VALUE)
    public ResponseEntity<String> getShipment(
            @PathVariable String shipmentId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.substring(7).isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_XML)
                    .body("<error>unauthorized</error>");
        }

        if ("SHP-429".equals(shipmentId)) {
            log.warn("Simulated logistics API returning 429 for {}", shipmentId);
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, "3")
                    .contentType(MediaType.APPLICATION_XML)
                    .body("<error>rate_limited</error>");
        }

        if ("SHP-ERROR".equals(shipmentId)) {
            log.warn("Simulated logistics API returning 503 for {}", shipmentId);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .contentType(MediaType.APPLICATION_XML)
                    .body("<error>simulated_logistics_unavailable</error>");
        }

        if ("SHP-BAD-XML".equals(shipmentId)) {
            log.warn("Simulated logistics API returning malformed XML for {}", shipmentId);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_XML)
                    .body("<shipment><shipmentId>SHP-BAD-XML</shipmentId><unclosed>");
        }

        String xml = SIMULATED_SHIPMENTS_XML.get(shipmentId);
        if (xml == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.APPLICATION_XML)
                    .body("<error>shipment_not_found</error>");
        }

        log.info("Simulated logistics API returning XML for {}", shipmentId);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_XML)
                .body(xml);
    }
}
