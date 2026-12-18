package com.domesly.supplierwebhook.service.enrichment;

import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import com.domesly.supplierwebhook.config.SupplierApiProperties;
import com.domesly.supplierwebhook.service.oauth.OAuth2AuthorizedHttpClient;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenClient;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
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

class SupplierApiClientTest {

    private MockRestServiceServer oauthServer;
    private MockRestServiceServer supplierServer;
    private SupplierApiClient supplierApiClient;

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

        SupplierApiProperties supplierProperties = new SupplierApiProperties();
        supplierProperties.setBaseUrl("https://suppliers.example.test/v1/suppliers");

        RestClient.Builder supplierBuilder = RestClient.builder();
        supplierServer = MockRestServiceServer.bindTo(supplierBuilder).build();

        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        supplierApiClient = new SupplierApiClient(supplierProperties, authorizedHttpClient, supplierBuilder, objectMapper, new TokenBucketRateLimiter(1000, 1000));
    }

    @Test
    void fetchesAndParsesSupplierJsonWithBearerToken() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-1\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-100"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok-1"))
                .andRespond(withSuccess("""
                        {
                          "supplierId": "SUP-100",
                          "name": "Acme Global Components",
                          "status": "ACTIVE",
                          "country": "US",
                          "tier": "PREFERRED",
                          "leadTimeDays": 5,
                          "contactEmail": "ops@acme.example",
                          "updatedAt": "2026-01-15T10:00:00Z"
                        }
                        """, MediaType.APPLICATION_JSON));

        SupplierProfile profile = supplierApiClient.fetchSupplier("SUP-100");
        assertThat(profile.supplierId()).isEqualTo("SUP-100");
        assertThat(profile.name()).isEqualTo("Acme Global Components");
        assertThat(profile.status()).isEqualTo("ACTIVE");
        assertThat(profile.leadTimeDays()).isEqualTo(5);
        oauthServer.verify();
        supplierServer.verify();
    }

    @Test
    void reusesCachedTokenAndRefreshesOnceOn401() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-initial\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-refreshed\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-1"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok-initial"))
                .andRespond(withSuccess("{\"supplierId\":\"SUP-1\",\"name\":\"One\"}", MediaType.APPLICATION_JSON));

        // Second call reuses tok-initial, receives 401, refreshes to tok-refreshed, and retries once.
        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-2"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok-initial"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-2"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok-refreshed"))
                .andRespond(withSuccess("{\"supplierId\":\"SUP-2\",\"name\":\"Two\"}", MediaType.APPLICATION_JSON));

        assertThat(supplierApiClient.fetchSupplier("SUP-1").name()).isEqualTo("One");
        assertThat(supplierApiClient.fetchSupplier("SUP-2").name()).isEqualTo("Two");

        oauthServer.verify();
        supplierServer.verify();
    }

    @Test
    void throwsNotFoundWhenSupplierIsMissing() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-1\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-404"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> supplierApiClient.fetchSupplier("SUP-404"))
                .isInstanceOf(SupplierApiException.class)
                .satisfies(ex -> assertThat(((SupplierApiException) ex).getErrorType())
                        .isEqualTo(SupplierApiException.ErrorType.NOT_FOUND));
    }

    @Test
    void throwsHttpErrorOnUpstreamFailure() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-1\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-503"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> supplierApiClient.fetchSupplier("SUP-503"))
                .isInstanceOf(SupplierApiException.class)
                .satisfies(ex -> assertThat(((SupplierApiException) ex).getErrorType())
                        .isEqualTo(SupplierApiException.ErrorType.HTTP_ERROR));
    }

    @Test
    void throwsInvalidJsonOnMalformedOrIncompleteResponse() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-1\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-BAD"))
                .andRespond(withSuccess("{not-valid-json", MediaType.APPLICATION_JSON));
        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-EMPTY"))
                .andRespond(withSuccess("{\"supplierId\":\"SUP-EMPTY\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> supplierApiClient.fetchSupplier("SUP-BAD"))
                .isInstanceOf(SupplierApiException.class)
                .satisfies(ex -> assertThat(((SupplierApiException) ex).getErrorType())
                        .isEqualTo(SupplierApiException.ErrorType.INVALID_JSON));

        assertThatThrownBy(() -> supplierApiClient.fetchSupplier("SUP-EMPTY"))
                .isInstanceOf(SupplierApiException.class)
                .satisfies(ex -> assertThat(((SupplierApiException) ex).getErrorType())
                        .isEqualTo(SupplierApiException.ErrorType.INVALID_JSON));
    }

    @Test
    void throwsTimeoutWhenSupplierRequestTimesOut() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-1\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-SLOW"))
                .andRespond(request -> {
                    throw new ResourceAccessException("I/O error", new SocketTimeoutException("Read timed out"));
                });

        assertThatThrownBy(() -> supplierApiClient.fetchSupplier("SUP-SLOW"))
                .isInstanceOf(SupplierApiException.class)
                .satisfies(ex -> assertThat(((SupplierApiException) ex).getErrorType())
                        .isEqualTo(SupplierApiException.ErrorType.TIMEOUT));
    }
    @Test
    void mapsUpstream429ToRateLimitedErrorAndPreservesRetryAfter() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"tok-429\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        supplierServer.expect(requestTo("https://suppliers.example.test/v1/suppliers/SUP-429"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .header(HttpHeaders.RETRY_AFTER, "3"));

        assertThatThrownBy(() -> supplierApiClient.fetchSupplier("SUP-429"))
                .isInstanceOf(SupplierApiException.class)
                .satisfies(ex -> {
                    SupplierApiException apiException = (SupplierApiException) ex;
                    assertThat(apiException.getErrorType()).isEqualTo(SupplierApiException.ErrorType.RATE_LIMITED);
                    assertThat(apiException.getMessage()).contains("3 seconds");
                });
        oauthServer.verify();
        supplierServer.verify();
    }

}
