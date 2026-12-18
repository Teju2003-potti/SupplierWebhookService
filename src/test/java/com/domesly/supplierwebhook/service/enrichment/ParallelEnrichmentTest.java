package com.domesly.supplierwebhook.service.enrichment;

import com.domesly.supplierwebhook.config.EnrichmentProperties;
import com.domesly.supplierwebhook.domain.WebhookEvent;
import com.domesly.supplierwebhook.repository.WebhookEventRepository;
import com.domesly.supplierwebhook.service.WebhookRetryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ParallelEnrichmentTest {

    private ThreadPoolTaskExecutor createBoundedExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(20);
        executor.setThreadNamePrefix("enrichment-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }

    @Test
    void executesSupplierAndLogisticsCallsConcurrentlyOnBoundedExecutor() {
        SupplierApiClient supplierClient = mock(SupplierApiClient.class);
        LogisticsApiClient logisticsClient = mock(LogisticsApiClient.class);

        CountDownLatch bothStarted = new CountDownLatch(2);
        AtomicReference<String> supplierThread = new AtomicReference<>();
        AtomicReference<String> logisticsThread = new AtomicReference<>();

        when(supplierClient.fetchSupplier("SUP-100")).thenAnswer(inv -> {
            supplierThread.set(Thread.currentThread().getName());
            bothStarted.countDown();
            assertThat(bothStarted.await(2, TimeUnit.SECONDS)).isTrue();
            return new SupplierProfile("SUP-100", "Acme", "ACTIVE", "US", "TIER_1", 4, "a@b.c", Instant.now());
        });

        when(logisticsClient.fetchShipment("SHP-100")).thenAnswer(inv -> {
            logisticsThread.set(Thread.currentThread().getName());
            bothStarted.countDown();
            assertThat(bothStarted.await(2, TimeUnit.SECONDS)).isTrue();
            return new LogisticsShipmentInfo("SHP-100", "TRK-1", "DHL", "IN_TRANSIT", "NL", "US", "2026-12-22");
        });

        ThreadPoolTaskExecutor executor = createBoundedExecutor();
        try {
            EnrichmentProperties props = new EnrichmentProperties();
            props.setOverallTimeoutMs(3000);

            WebhookEnrichmentService service = new WebhookEnrichmentService(
                    supplierClient,
                    logisticsClient,
                    new LogisticsXmlParser(),
                    new ObjectMapper().registerModule(new JavaTimeModule()),
                    executor,
                    props
            );

            EnrichmentResult result = service.enrichParallel(
                    "demo-tenant",
                    "evt-parallel-1",
                    "{\"supplierId\":\"SUP-100\",\"shipmentId\":\"SHP-100\"}",
                    false,
                    false
            );

            assertThat(result.hasAnyFailure()).isFalse();
            assertThat(result.supplierProfile()).isNotNull();
            assertThat(result.logisticsInfo()).isNotNull();
            assertThat(supplierThread.get()).startsWith("enrichment-");
            assertThat(logisticsThread.get()).startsWith("enrichment-");
            assertThat(supplierThread.get()).isNotEqualTo(logisticsThread.get());
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void partialFailurePreservesSuccessfulSupplierResultAndRetriesOnlyMissingSide() {
        SupplierApiClient supplierClient = mock(SupplierApiClient.class);
        LogisticsApiClient logisticsClient = mock(LogisticsApiClient.class);

        when(supplierClient.fetchSupplier("SUP-100")).thenReturn(
                new SupplierProfile("SUP-100", "Acme", "ACTIVE", "US", "TIER_1", 4, "a@b.c", Instant.now()));
        when(logisticsClient.fetchShipment("SHP-100"))
                .thenThrow(new LogisticsApiException(LogisticsApiException.ErrorType.NOT_FOUND, "Shipment not found"))
                .thenReturn(new LogisticsShipmentInfo("SHP-100", "TRK-1", "DHL", "IN_TRANSIT", "NL", "US", "2026-12-22"));

        ThreadPoolTaskExecutor executor = createBoundedExecutor();
        try {
            EnrichmentProperties props = new EnrichmentProperties();
            props.setOverallTimeoutMs(3000);

            WebhookEnrichmentService service = new WebhookEnrichmentService(
                    supplierClient,
                    logisticsClient,
                    new LogisticsXmlParser(),
                    new ObjectMapper().registerModule(new JavaTimeModule()),
                    executor,
                    props
            );

            EnrichmentResult firstAttempt = service.enrichParallel(
                    "demo-tenant",
                    "evt-partial-1",
                    "{\"supplierId\":\"SUP-100\",\"shipmentId\":\"SHP-100\"}",
                    false,
                    false
            );

            assertThat(firstAttempt.hasAnyFailure()).isTrue();
            assertThat(firstAttempt.hasAnySuccess()).isTrue();
            assertThat(firstAttempt.supplierProfile()).isNotNull();
            assertThat(firstAttempt.supplierProfile().name()).isEqualTo("Acme");
            assertThat(firstAttempt.logisticsInfo()).isNull();
            assertThat(firstAttempt.logisticsError()).contains("Shipment not found");

            // On retry, supplierAlreadyEnriched=true avoids duplicate supplier call while retrying logistics.
            EnrichmentResult retryAttempt = service.enrichParallel(
                    "demo-tenant",
                    "evt-partial-1",
                    "{\"supplierId\":\"SUP-100\",\"shipmentId\":\"SHP-100\"}",
                    true,
                    false
            );

            assertThat(retryAttempt.hasAnyFailure()).isFalse();
            assertThat(retryAttempt.supplierRequested()).isFalse();
            assertThat(retryAttempt.logisticsInfo()).isNotNull();
            assertThat(retryAttempt.logisticsInfo().carrier()).isEqualTo("DHL");

            verify(supplierClient, times(1)).fetchSupplier("SUP-100");
            verify(logisticsClient, times(2)).fetchShipment("SHP-100");
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void overallTimeoutPreservesAlreadyCompletedCall() {
        SupplierApiClient supplierClient = mock(SupplierApiClient.class);
        LogisticsApiClient logisticsClient = mock(LogisticsApiClient.class);

        when(supplierClient.fetchSupplier("SUP-100")).thenReturn(
                new SupplierProfile("SUP-100", "Acme", "ACTIVE", "US", "TIER_1", 4, "a@b.c", Instant.now()));
        when(logisticsClient.fetchShipment("SHP-SLOW")).thenAnswer(inv -> {
            Thread.sleep(500);
            return new LogisticsShipmentInfo("SHP-SLOW", "TRK-2", "FedEx", "OK", "DE", "US", "2026-12-23");
        });

        ThreadPoolTaskExecutor executor = createBoundedExecutor();
        try {
            EnrichmentProperties props = new EnrichmentProperties();
            props.setOverallTimeoutMs(120);

            WebhookEnrichmentService service = new WebhookEnrichmentService(
                    supplierClient,
                    logisticsClient,
                    new LogisticsXmlParser(),
                    new ObjectMapper().registerModule(new JavaTimeModule()),
                    executor,
                    props
            );

            EnrichmentResult result = service.enrichParallel(
                    "demo-tenant",
                    "evt-timeout-1",
                    "{\"supplierId\":\"SUP-100\",\"shipmentId\":\"SHP-SLOW\"}",
                    false,
                    false
            );

            assertThat(result.supplierProfile()).isNotNull();
            assertThat(result.supplierError()).isNull();
            assertThat(result.logisticsInfo()).isNull();
            assertThat(result.logisticsError()).contains("timed out");
        } finally {
            executor.shutdown();
        }
    }
}
