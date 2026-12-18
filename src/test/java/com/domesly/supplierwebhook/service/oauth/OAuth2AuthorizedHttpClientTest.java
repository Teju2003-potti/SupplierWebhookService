package com.domesly.supplierwebhook.service.oauth;

import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OAuth2AuthorizedHttpClientTest {

    private MockRestServiceServer oauthServer;
    private MockRestServiceServer apiServer;
    private OAuth2TokenClient tokenClient;
    private OAuth2TokenService tokenService;
    private OAuth2AuthorizedHttpClient authorizedHttpClient;
    private RestClient apiClient;

    @BeforeEach
    void setUp() {
        OAuth2ClientProperties properties = new OAuth2ClientProperties();
        properties.setTokenUri("https://auth.example.test/oauth/token");
        properties.setClientId("domesly-client");
        properties.setClientSecret("super-secret");
        properties.setScope("suppliers.read");

        RestClient.Builder oauthBuilder = RestClient.builder();
        oauthServer = MockRestServiceServer.bindTo(oauthBuilder).build();
        tokenClient = new OAuth2TokenClient(properties, oauthBuilder);
        tokenService = new OAuth2TokenService(
                tokenClient, properties, Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        authorizedHttpClient = new OAuth2AuthorizedHttpClient(tokenService);

        RestClient.Builder apiBuilder = RestClient.builder();
        apiServer = MockRestServiceServer.bindTo(apiBuilder).build();
        apiClient = apiBuilder.build();
    }

    @Test
    void tokenClientSendsClientCredentialsFormAndParsesResponse() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(containsString("grant_type=client_credentials")))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(containsString("client_id=domesly-client")))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(containsString("client_secret=super-secret")))
                .andRespond(withSuccess(
                        "{\"access_token\":\"fresh-token-1\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        OAuth2TokenResponse response = tokenClient.fetchClientCredentialsToken();
        assertThat(response.accessToken()).isEqualTo("fresh-token-1");
        assertThat(response.expiresIn()).isEqualTo(300);
        assertThat(response.toString()).doesNotContain("fresh-token-1").contains("[REDACTED]");
        oauthServer.verify();
    }

    @Test
    void tokenClientRejectsBlankAccessToken() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> tokenClient.fetchClientCredentialsToken())
                .isInstanceOf(OAuth2TokenException.class)
                .hasMessageContaining("empty access token");
    }

    @Test
    void retriesExactlyOnceOnHttp401WithRefreshedToken() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"stale-token\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"refreshed-token\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        apiServer.expect(requestTo("https://api.example.test/suppliers/S-1"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header(
                        HttpHeaders.AUTHORIZATION, "Bearer stale-token"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        apiServer.expect(requestTo("https://api.example.test/suppliers/S-1"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header(
                        HttpHeaders.AUTHORIZATION, "Bearer refreshed-token"))
                .andRespond(withSuccess("{\"supplierId\":\"S-1\"}", MediaType.APPLICATION_JSON));

        String body = authorizedHttpClient.executeWithBearerRetry(token ->
                apiClient.get()
                        .uri("https://api.example.test/suppliers/S-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .retrieve()
                        .body(String.class));

        assertThat(body).isEqualTo("{\"supplierId\":\"S-1\"}");
        oauthServer.verify();
        apiServer.verify();
    }

    @Test
    void doesNotRetryMoreThanOnceWhenSecondAttemptAlsoReturns401() {
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"token-a\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));
        oauthServer.expect(requestTo("https://auth.example.test/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"token-b\",\"token_type\":\"Bearer\",\"expires_in\":300}",
                        MediaType.APPLICATION_JSON));

        apiServer.expect(requestTo("https://api.example.test/suppliers/S-1"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        apiServer.expect(requestTo("https://api.example.test/suppliers/S-1"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> authorizedHttpClient.executeWithBearerRetry(token ->
                apiClient.get()
                        .uri("https://api.example.test/suppliers/S-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .retrieve()
                        .body(String.class)))
                .isInstanceOf(HttpClientErrorException.Unauthorized.class);

        oauthServer.verify();
        apiServer.verify();
    }
}
