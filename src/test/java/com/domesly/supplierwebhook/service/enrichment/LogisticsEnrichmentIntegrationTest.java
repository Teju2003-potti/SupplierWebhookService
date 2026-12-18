package com.domesly.supplierwebhook.service.enrichment;

import com.domesly.supplierwebhook.config.LogisticsApiProperties;
import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import com.domesly.supplierwebhook.domain.WebhookEvent;
import com.domesly.supplierwebhook.repository.WebhookEventRepository;
import com.domesly.supplierwebhook.service.WebhookIngestionService;
import com.domesly.supplierwebhook.service.WebhookRetryService;
import com.domesly.supplierwebhook.service.oauth.OAuth2AuthorizedHttpClient;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.retry.poll-interval-ms=60000",
                "app.oauth2.mock.enabled=true",
                "app.logistics-api.mock.enabled=true",
                "app.tenant-secrets.demo-tenant=local-demo-secret-change-me"
        }
)
class LogisticsEnrichmentIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private OAuth2ClientProperties oauthProperties;

    @Autowired
    private LogisticsApiProperties logisticsProperties;

    @Autowired
    private OAuth2TokenService tokenService;

    @Autowired
    private OAuth2AuthorizedHttpClient authorizedHttpClient;

    @Autowired
    private LogisticsXmlParser xmlParser;

    @Autowired
    private WebhookIngestionService ingestionService;

    @Autowired
    private WebhookRetryService retryService;

    @Autowired
    private WebhookEventRepository repository;

    @BeforeEach
    void configureMockUrls() {
        oauthProperties.setTokenUri("http://localhost:" + port + "/mock/oauth/token");
        logisticsProperties.setBaseUrl("http://localhost:" + port + "/mock/logistics");
        tokenService.invalidate();
    }

    @Test
    void enrichesXmlWebhookFromMockLogisticsApiWithoutMutatingPayload() throws Exception {
        String eventId = "log-xml-" + System.nanoTime();
        String payload = "<webhook><type>shipment.updated</type><shipmentId>SHP-100</shipmentId></webhook>";
        String sig = sign(payload, "local-demo-secret-change-me");

        var ingested = ingestionService.ingest("demo-tenant", eventId, sig, payload);
        assertThat(ingested.status()).isEqualTo("ACCEPTED");

        retryService.processDueEvents();

        WebhookEvent saved = repository.findByTenantIdAndEventId("demo-tenant", eventId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo("PROCESSED");
        assertThat(saved.getEnrichmentStatus()).isEqualTo("ENRICHED");
        assertThat(saved.getShipmentId()).isEqualTo("SHP-100");
        assertThat(saved.getLogisticsCarrier()).isEqualTo("DHL Express");
        assertThat(saved.getLogisticsStatus()).isEqualTo("IN_TRANSIT");
        assertThat(saved.getLogisticsTrackingNumber()).isEqualTo("TRK-99887766");
        assertThat(saved.getLogisticsEnrichmentJson()).contains("DHL Express");
        assertThat(saved.getPayload()).isEqualTo(payload);
    }

    @Test
    void missingShipmentMovesEventToDeadLetterAfterThreeAttempts() throws Exception {
        String eventId = "log-miss-" + System.nanoTime();
        String payload = "{\"type\":\"shipment.updated\",\"shipmentId\":\"SHP-MISSING\"}";
        String sig = sign(payload, "local-demo-secret-change-me");

        ingestionService.ingest("demo-tenant", eventId, sig, payload);
        retryService.processDueEvents();

        WebhookEvent first = repository.findByTenantIdAndEventId("demo-tenant", eventId).orElseThrow();
        assertThat(first.getStatus()).isEqualTo("RETRY_SCHEDULED");
        assertThat(first.getEnrichmentStatus()).isEqualTo("FAILED");
        assertThat(first.getPayload()).isEqualTo(payload);

        first.recordFailure("test clock adjustment", Instant.now().minusSeconds(30));
        repository.saveAndFlush(first);
        retryService.processDueEvents();

        WebhookEvent third = repository.findByTenantIdAndEventId("demo-tenant", eventId).orElseThrow();
        assertThat(third.getStatus()).isEqualTo("DEAD_LETTER");
        assertThat(third.getAttempts()).isEqualTo(3);
        assertThat(third.getLastError()).contains("Shipment not found: SHP-MISSING");
        assertThat(third.getPayload()).isEqualTo(payload);
    }

    @Test
    void realSocketReadTimeoutMapsToLogisticsTimeoutError() throws Exception {
        HttpServer slowServer = HttpServer.create(new InetSocketAddress(0), 0);
        slowServer.createContext("/slow/SHP-100", exchange -> {
            try {
                Thread.sleep(400);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "<shipment><shipmentId>SHP-100</shipmentId><trackingNumber>T</trackingNumber><carrier>C</carrier><status>OK</status></shipment>"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        slowServer.start();

        try {
            LogisticsApiProperties shortTimeoutProps = new LogisticsApiProperties();
            shortTimeoutProps.setBaseUrl("http://localhost:" + slowServer.getAddress().getPort() + "/slow");

            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofMillis(500));
            factory.setReadTimeout(Duration.ofMillis(120));

            LogisticsApiClient timeoutClient = new LogisticsApiClient(
                    shortTimeoutProps,
                    authorizedHttpClient,
                    RestClient.builder().requestFactory(factory),
                    xmlParser,
                    new TokenBucketRateLimiter(1000, 1000)
            );

            assertThatThrownBy(() -> timeoutClient.fetchShipment("SHP-100"))
                    .isInstanceOf(LogisticsApiException.class)
                    .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                            .isEqualTo(LogisticsApiException.ErrorType.TIMEOUT));
        } finally {
            slowServer.stop(0);
        }
    }

    private static String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
