package com.domesly.supplierwebhook.service.enrichment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SupplierProfile(
        String supplierId,
        String name,
        String status,
        String country,
        String tier,
        Integer leadTimeDays,
        String contactEmail,
        Instant updatedAt
) {}
