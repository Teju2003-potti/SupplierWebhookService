package com.domesly.supplierwebhook.service.enrichment;

public record LogisticsShipmentInfo(
        String shipmentId,
        String trackingNumber,
        String carrier,
        String status,
        String origin,
        String destination,
        String estimatedDelivery
) {}
