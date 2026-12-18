package com.domesly.supplierwebhook.service.enrichment;

import com.domesly.supplierwebhook.config.SupplierApiProperties;
import com.domesly.supplierwebhook.service.oauth.OAuth2AuthorizedHttpClient;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;

@Component
public class SupplierApiClient {
    private final SupplierApiProperties properties;
    private final OAuth2AuthorizedHttpClient authorizedHttpClient;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final TokenBucketRateLimiter vendorRateLimiter;

    public SupplierApiClient(
            SupplierApiProperties properties,
            OAuth2AuthorizedHttpClient authorizedHttpClient,
            @Qualifier("supplierRestClientBuilder") RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            TokenBucketRateLimiter vendorRateLimiter) {
        this.properties = properties;
        this.authorizedHttpClient = authorizedHttpClient;
        this.restClient = restClientBuilder.build();
        this.objectMapper = objectMapper;
        this.vendorRateLimiter = vendorRateLimiter;
    }

    public SupplierProfile fetchSupplier(String supplierId) {
        if (supplierId == null || supplierId.isBlank()) {
            throw new IllegalArgumentException("supplierId must not be blank");
        }
        if (properties.getBaseUrl() == null || properties.getBaseUrl().isBlank()) {
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.NETWORK_ERROR,
                    "Supplier API base URL is not configured");
        }

        String uri = UriComponentsBuilder.fromUriString(properties.getBaseUrl())
                .pathSegment(supplierId.trim())
                .build()
                .toUriString();

        try {
            String rawJson = authorizedHttpClient.executeWithBearerRetry(token -> {
                    vendorRateLimiter.acquire("supplier");
                    return restClient.get()
                            .uri(uri)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .accept(MediaType.APPLICATION_JSON)
                            .retrieve()
                            .body(String.class);
            });

            return parseAndValidate(rawJson, supplierId);
        } catch (SupplierApiException ex) {
            throw ex;
        } catch (HttpClientErrorException.NotFound ex) {
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.NOT_FOUND,
                    "Supplier not found: " + supplierId, ex);
        } catch (HttpClientErrorException.TooManyRequests ex) {
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.RATE_LIMITED,
                    "Supplier API rate limit exceeded" + retryAfterSuffix(ex), ex);
        } catch (HttpClientErrorException.Unauthorized ex) {
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.UNAUTHORIZED,
                    "Supplier API rejected OAuth2 token after retry", ex);
        } catch (RestClientResponseException ex) {
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.HTTP_ERROR,
                    "Supplier API returned HTTP " + ex.getStatusCode().value(), ex);
        } catch (ResourceAccessException ex) {
            if (UpstreamTimeoutDetector.isTimeout(ex)) {
                throw new SupplierApiException(
                        SupplierApiException.ErrorType.TIMEOUT,
                        "Supplier API request timed out for supplier " + supplierId, ex);
            }
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.NETWORK_ERROR,
                    "Supplier API connection failed for supplier " + supplierId, ex);
        } catch (OAuth2TokenException ex) {
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.UNAUTHORIZED,
                    "Unable to acquire OAuth2 token for Supplier API", ex);
        }
    }

    private String retryAfterSuffix(HttpClientErrorException ex) {
        String retryAfter = ex.getResponseHeaders() == null ? null : ex.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        return retryAfter == null ? "" : "; retry after " + retryAfter + " seconds";
    }

    private SupplierProfile parseAndValidate(String rawJson, String requestedSupplierId) {
        if (rawJson == null || rawJson.isBlank()) {
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.INVALID_JSON,
                    "Supplier API returned empty response for supplier " + requestedSupplierId);
        }
        try {
            SupplierProfile profile = objectMapper.readValue(rawJson, SupplierProfile.class);
            if (profile == null
                    || profile.supplierId() == null || profile.supplierId().isBlank()
                    || profile.name() == null || profile.name().isBlank()) {
                throw new SupplierApiException(
                        SupplierApiException.ErrorType.INVALID_JSON,
                        "Supplier JSON response is missing required fields (supplierId, name)");
            }
            return profile;
        } catch (JsonProcessingException ex) {
            throw new SupplierApiException(
                    SupplierApiException.ErrorType.INVALID_JSON,
                    "Supplier API returned invalid JSON for supplier " + requestedSupplierId, ex);
        }
    }
}
