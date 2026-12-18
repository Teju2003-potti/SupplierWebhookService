package com.domesly.supplierwebhook.service.enrichment;

import com.domesly.supplierwebhook.config.LogisticsApiProperties;
import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import com.domesly.supplierwebhook.service.oauth.OAuth2AuthorizedHttpClient;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenClient;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class LogisticsApiClientTest {

    private MockRestServiceServer oauthServer;
    private MockRestServiceServer logisticsServer;
    private LogisticsApiClient logisticsApiClient;

    @BeforeEach
    void setUp() {
        OAuth2ClientProperties oauthProperties = new OAuth2ClientProperties();
        oauthProperties.setTokenUri("https://auth.example.test/oauth/token");
        oauthProperties.setClientId("client-1");
        oauthProperties.setClientSecret("secret-1");

        RestClient.Builder oauthBuilder = RestClient.builder();
        oauthServer = MockRestServiceServer.bindTo(oauthBuilder).build();
        OAuth2TokenClient tokenClient = new OAuth2TokenClient(oauthProperties, oauthBuilder);
        OAuth2TokenService tokenService = new OAuth2TokenService(
                tokenClient,
                oauthProperties,
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)
        );
        OAuth2AuthorizedHttpClient authorizedHttpClient = new OAuth2AuthorizedHttpClient(tokenService);

        LogisticsApiProperties logisticsProperties = new LogisticsApiProperties();
        logisticsProperties.setBaseUrl("https://logistics.example.test/v1/shipments");

        RestClient.Builder logisticsBuilder = RestClient.builder();
        logisticsServer = MockRestServiceServer.bindTo(logisticsBuilder).build();

        logisticsApiClient = new LogisticsApiClient(
                logisticsProperties,
                authorizedHttpClient,
                logisticsBuilder,
                new LogisticsXmlParser(),
                new TokenBucketRateLimiter(1000, 1000)
        );
    }

    @Test
    void fetchesAndParsesLogisticsXmlWithBearerToken() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-xml-1\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        logisticsServer.expect(requestTo("https://logistics.example.test/v1/shipments/SHP-100"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok-xml-1"))
                .andRespond(withSuccess("""
                        <shipment>
                          <shipmentId>SHP-100</shipmentId>
                          <trackingNumber>TRK-99887766</trackingNumber>
                          <carrier>DHL Express</carrier>
                          <status>IN_TRANSIT</status>
                        </shipment>
                        """, MediaType.APPLICATION_XML));

        LogisticsShipmentInfo info = logisticsApiClient.fetchShipment("SHP-100");
        assertThat(info.shipmentId()).isEqualTo("SHP-100");
        assertThat(info.carrier()).isEqualTo("DHL Express");
        assertThat(info.trackingNumber()).isEqualTo("TRK-99887766");
        oauthServer.verify();
        logisticsServer.verify();
    }

    @Test
    void refreshesOAuthTokenOnceOn401() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-stale\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-fresh\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        logisticsServer.expect(requestTo("https://logistics.example.test/v1/shipments/SHP-100"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok-stale"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        logisticsServer.expect(requestTo("https://logistics.example.test/v1/shipments/SHP-100"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok-fresh"))
                .andRespond(withSuccess("""
                        <shipment>
                          <shipmentId>SHP-100</shipmentId>
                          <trackingNumber>TRK-1</trackingNumber>
                          <carrier>UPS</carrier>
                          <status>DELIVERED</status>
                        </shipment>
                        """, MediaType.APPLICATION_XML));

        LogisticsShipmentInfo info = logisticsApiClient.fetchShipment("SHP-100");
        assertThat(info.status()).isEqualTo("DELIVERED");
        oauthServer.verify();
        logisticsServer.verify();
    }

    @Test
    void mapsNotFoundServerErrorsInvalidXmlAndTimeouts() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-1\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        logisticsServer.expect(requestTo("https://logistics.example.test/v1/shipments/SHP-404"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        logisticsServer.expect(requestTo("https://logistics.example.test/v1/shipments/SHP-503"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        logisticsServer.expect(requestTo("https://logistics.example.test/v1/shipments/SHP-BAD"))
                .andRespond(withSuccess("<shipment><broken>", MediaType.APPLICATION_XML));
        logisticsServer.expect(requestTo("https://logistics.example.test/v1/shipments/SHP-SLOW"))
                .andRespond(req -> {
                    throw new ResourceAccessException("I/O error", new SocketTimeoutException("Read timed out"));
                });

        assertThatThrownBy(() -> logisticsApiClient.fetchShipment("SHP-404"))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                        .isEqualTo(LogisticsApiException.ErrorType.NOT_FOUND));

        assertThatThrownBy(() -> logisticsApiClient.fetchShipment("SHP-503"))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                        .isEqualTo(LogisticsApiException.ErrorType.HTTP_ERROR));

        assertThatThrownBy(() -> logisticsApiClient.fetchShipment("SHP-BAD"))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                        .isEqualTo(LogisticsApiException.ErrorType.INVALID_XML));

        assertThatThrownBy(() -> logisticsApiClient.fetchShipment("SHP-SLOW"))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                        .isEqualTo(LogisticsApiException.ErrorType.TIMEOUT));
    }
    @Test
    void mapsUpstream429ToRateLimitedErrorAndPreservesRetryAfter() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-429\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        logisticsServer.expect(requestTo("https://logistics.example.test/v1/shipments/SHP-429"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .header(HttpHeaders.RETRY_AFTER, "3"));

        assertThatThrownBy(() -> logisticsApiClient.fetchShipment("SHP-429"))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> {
                    LogisticsApiException apiException = (LogisticsApiException) ex;
                    assertThat(apiException.getErrorType()).isEqualTo(LogisticsApiException.ErrorType.RATE_LIMITED);
                    assertThat(apiException.getMessage()).contains("3 seconds");
                });
        oauthServer.verify();
        logisticsServer.verify();
    }

}
