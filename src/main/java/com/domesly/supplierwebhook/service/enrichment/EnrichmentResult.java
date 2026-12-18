package com.domesly.supplierwebhook.service.enrichment;

import java.util.ArrayList;
import java.util.List;

public record EnrichmentResult(
        boolean supplierRequested,
        SupplierProfile supplierProfile,
        String supplierJson,
        String supplierError,
        boolean logisticsRequested,
        LogisticsShipmentInfo logisticsInfo,
        String logisticsJson,
        String logisticsError
) {
    public boolean hasAnyFailure() {
        return supplierError != null || logisticsError != null;
    }

    public boolean hasAnySuccess() {
        return supplierProfile != null || logisticsInfo != null;
    }

    public String combinedErrorMessage() {
        List<String> errors = new ArrayList<>(2);
        if (supplierError != null) {
            errors.add("Supplier: " + supplierError);
        }
        if (logisticsError != null) {
            errors.add("Logistics: " + logisticsError);
        }
        return String.join("; ", errors);
    }
}
