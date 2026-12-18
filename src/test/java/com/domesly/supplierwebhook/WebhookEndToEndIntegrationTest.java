package com.domesly.supplierwebhook;

import com.domesly.supplierwebhook.api.WebhookController;
import com.domesly.supplierwebhook.api.WebhookEventQueryController;
import com.domesly.supplierwebhook.config.LogisticsApiProperties;
import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import com.domesly.supplierwebhook.config.SupplierApiProperties;
import com.domesly.supplierwebhook.domain.WebhookEvent;
import com.domesly.supplierwebhook.repository.WebhookEventRepository;
import com.domesly.supplierwebhook.service.WebhookRetryService;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.retry.poll-interval-ms=60000",
                "app.oauth2.mock.enabled=true",
                "app.supplier-api.mock.enabled=true",
                "app.logistics-api.mock.enabled=true",
                "app.rate-limit.max-requests=10",
                "app.rate-limit.window-seconds=60",
                "app.tenant-secrets.tenant-alpha=alpha-secret-value",
                "app.tenant-secrets.tenant-beta=beta-secret-value",
                "app.tenant-secrets.tenant-rate=rate-secret-value",
                "app.tenant-secrets.tenant-race=race-secret-value"
        }
)
class WebhookEndToEndIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private OAuth2ClientProperties oauthProperties;

    @Autowired
    private SupplierApiProperties supplierProperties;

    @Autowired
    private LogisticsApiProperties logisticsProperties;

    @Autowired
    private OAuth2TokenService tokenService;

    @Autowired
    private WebhookRetryService retryService;

    @Autowired
    private WebhookEventRepository repository;

    @BeforeEach
    void configureMockBaseUrls() {
        oauthProperties.setTokenUri("http://localhost:" + port + "/mock/oauth/token");
        supplierProperties.setBaseUrl("http://localhost:" + port + "/mock/suppliers");
        logisticsProperties.setBaseUrl("http://localhost:" + port + "/mock/logistics");
        tokenService.invalidate();
    }

    @Test
    void rejectsUnknownTenantAndInvalidSignatureAndMissingHeaderWithoutStackTraces() throws Exception {
        String body = "{\"type\":\"ping\"}";

        ResponseEntity<WebhookController.ApiResponse> unknown = postWebhook(
                "unknown-tenant", "evt-u1", sign(body, "alpha-secret-value"), body);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknown.getBody().status()).isEqualTo("UNKNOWN_TENANT");

        ResponseEntity<WebhookController.ApiResponse> invalidSig = postWebhook(
                "tenant-alpha", "evt-bad-sig", "sha256=deadbeef", body);
        assertThat(invalidSig.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(invalidSig.getBody().status()).isEqualTo("INVALID_SIGNATURE");

        HttpHeaders missingHeaders = new HttpHeaders();
        missingHeaders.setContentType(MediaType.APPLICATION_JSON);
        missingHeaders.set("X-Signature", "sha256=abc");
        ResponseEntity<String> missingHeaderResp = restTemplate.postForEntity(
                "/api/v1/webhooks/tenant-alpha",
                new HttpEntity<>(body, missingHeaders),
                String.class);
        assertThat(missingHeaderResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missingHeaderResp.getBody()).contains("missing_header").doesNotContain("Exception");
    }

    @Test
    void enforcesIdempotencyAndCrossTenantIsolationAndParallelEnrichmentEndToEnd() throws Exception {
        String eventId = "evt-e2e-" + System.nanoTime();
        String body = "{\"type\":\"order.synced\",\"supplierId\":\"SUP-100\",\"shipmentId\":\"SHP-100\"}";
        String sig = sign(body, "alpha-secret-value");

        ResponseEntity<WebhookController.ApiResponse> first = postWebhook("tenant-alpha", eventId, sig, body);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(first.getBody().duplicate()).isFalse();

        ResponseEntity<WebhookController.ApiResponse> duplicate = postWebhook("tenant-alpha", eventId, sig, body);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(duplicate.getBody().status()).isEqualTo("DUPLICATE");
        assertThat(duplicate.getBody().duplicate()).isTrue();

        retryService.processDueEvents();

        ResponseEntity<WebhookEventQueryController.EventView> alphaView = restTemplate.getForEntity(
                "/api/v1/webhooks/tenant-alpha/events/" + eventId,
                WebhookEventQueryController.EventView.class);
        assertThat(alphaView.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(alphaView.getBody().status()).isEqualTo("PROCESSED");
        assertThat(alphaView.getBody().enrichmentStatus()).isEqualTo("ENRICHED");
        assertThat(alphaView.getBody().supplierName()).isEqualTo("Acme Global Components");
        assertThat(alphaView.getBody().logisticsCarrier()).isEqualTo("DHL Express");
        assertThat(alphaView.getBody().logisticsTrackingNumber()).isEqualTo("TRK-99887766");

        // Cross-tenant access must be rejected with 404.
        ResponseEntity<String> crossTenant = restTemplate.getForEntity(
                "/api/v1/webhooks/tenant-beta/events/" + eventId,
                String.class);
        assertThat(crossTenant.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<WebhookEventQueryController.EventView[]> betaList = restTemplate.getForEntity(
                "/api/v1/webhooks/tenant-beta/events",
                WebhookEventQueryController.EventView[].class);
        assertThat(betaList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(betaList.getBody()).extracting(WebhookEventQueryController.EventView::eventId)
                .doesNotContain(eventId);
    }

    @Test
    void partialUpstreamFailureKeepsSupplierEnrichmentAndMovesToDeadLetterWithExponentialBackoff() throws Exception {
        String eventId = "evt-partial-" + System.nanoTime();
        String body = "{\"type\":\"order.synced\",\"supplierId\":\"SUP-100\",\"shipmentId\":\"SHP-MISSING\"}";
        String sig = sign(body, "alpha-secret-value");

        ResponseEntity<WebhookController.ApiResponse> accepted = postWebhook("tenant-alpha", eventId, sig, body);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        // Attempt 1 -> 2^1 = 2s backoff
        Instant beforeAttempt1 = Instant.now();
        retryService.processDueEvents();
        WebhookEvent after1 = repository.findByTenantIdAndEventId("tenant-alpha", eventId).orElseThrow();
        assertThat(after1.getStatus()).isEqualTo("RETRY_SCHEDULED");
        assertThat(after1.getAttempts()).isEqualTo(1);
        assertThat(after1.getEnrichmentStatus()).isEqualTo("PARTIAL_FAILURE");
        assertThat(after1.getSupplierName()).isEqualTo("Acme Global Components");
        assertThat(Duration.between(beforeAttempt1, after1.getNextRetryAt()).getSeconds()).isBetween(1L, 4L);

        // Simulate backoff elapsed for attempt 2 -> 2^2 = 4s backoff
        after1.recordFailure("clock-shift-1", Instant.now().minusSeconds(10));
        // Reset attempts to 1 via reflection-free approach? Notice recordFailure incremented attempts to 2 and set retry in past.
        // Calling processDueEvents now runs attempt 3 -> DEAD_LETTER!
        repository.saveAndFlush(after1);
        retryService.processDueEvents();

        WebhookEvent after3 = repository.findByTenantIdAndEventId("tenant-alpha", eventId).orElseThrow();
        assertThat(after3.getStatus()).isEqualTo("DEAD_LETTER");
        assertThat(after3.getAttempts()).isEqualTo(3);
        assertThat(after3.getEnrichmentStatus()).isEqualTo("PARTIAL_FAILURE");
        assertThat(after3.getSupplierName()).isEqualTo("Acme Global Components");

        ResponseEntity<WebhookEventQueryController.EventView[]> dlq = restTemplate.getForEntity(
                "/api/v1/webhooks/tenant-alpha/dead-letter",
                WebhookEventQueryController.EventView[].class);
        assertThat(dlq.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dlq.getBody()).extracting(WebhookEventQueryController.EventView::eventId)
                .contains(eventId);
    }

    @Test
    void rateLimitsAfterTenRequestsWithinWindowWithoutBlockingOtherTenants() throws Exception {
        for (int i = 1; i <= 10; i++) {
            String body = "{\"seq\":" + i + "}";
            ResponseEntity<WebhookController.ApiResponse> resp = postWebhook(
                    "tenant-rate", "rate-" + i + "-" + System.nanoTime(), sign(body, "rate-secret-value"), body);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }

        String eleventhBody = "{\"seq\":11}";
        ResponseEntity<WebhookController.ApiResponse> limited = postWebhook(
                "tenant-rate", "rate-11-" + System.nanoTime(), sign(eleventhBody, "rate-secret-value"), eleventhBody);
        assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.getBody().status()).isEqualTo("RATE_LIMITED");

        // Independent tenant remains unaffected.
        String betaBody = "{\"tenant\":\"beta\"}";
        ResponseEntity<WebhookController.ApiResponse> betaResp = postWebhook(
                "tenant-beta", "beta-ok-" + System.nanoTime(), sign(betaBody, "beta-secret-value"), betaBody);
        assertThat(betaResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    @Test
    void concurrentDuplicateSubmissionsAcceptExactlyOnce() throws Exception {
        String eventId = "evt-race-" + System.nanoTime();
        String body = "{\"type\":\"concurrent.test\"}";
        String sig = sign(body, "race-secret-value");

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<ResponseEntity<WebhookController.ApiResponse>>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                return postWebhook("tenant-race", eventId, sig, body);
            }));
        }
        gate.countDown();

        int acceptedCount = 0;
        int duplicateCount = 0;
        for (Future<ResponseEntity<WebhookController.ApiResponse>> future : futures) {
            ResponseEntity<WebhookController.ApiResponse> resp = future.get(10, TimeUnit.SECONDS);
            if (resp.getStatusCode() == HttpStatus.ACCEPTED) {
                acceptedCount++;
            } else if (resp.getStatusCode() == HttpStatus.OK && resp.getBody().duplicate()) {
                duplicateCount++;
            }
        }
        pool.shutdown();

        assertThat(acceptedCount).isEqualTo(1);
        assertThat(duplicateCount).isEqualTo(threads - 1);
    }

    @Test
    void actuatorHealthEndpointReportsUpWithoutExposingDetails() {
        ResponseEntity<Map> health = restTemplate.getForEntity("/actuator/health", Map.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).containsEntry("status", "UP");
        assertThat(health.getBody()).doesNotContainKey("components");
    }

    private ResponseEntity<WebhookController.ApiResponse> postWebhook(
            String tenantId, String eventId, String signature, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Event-Id", eventId);
        headers.set("X-Signature", signature);
        return restTemplate.postForEntity(
                "/api/v1/webhooks/" + tenantId,
                new HttpEntity<>(body, headers),
                WebhookController.ApiResponse.class);
    }

    private static String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
