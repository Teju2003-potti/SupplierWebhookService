package com.domesly.supplierwebhook.service.enrichment;

import com.domesly.supplierwebhook.config.LogisticsApiProperties;
import com.domesly.supplierwebhook.service.oauth.OAuth2AuthorizedHttpClient;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class LogisticsApiClient {
    private final LogisticsApiProperties properties;
    private final OAuth2AuthorizedHttpClient authorizedHttpClient;
    private final RestClient restClient;
    private final LogisticsXmlParser xmlParser;
    private final TokenBucketRateLimiter vendorRateLimiter;

    public LogisticsApiClient(
            LogisticsApiProperties properties,
            OAuth2AuthorizedHttpClient authorizedHttpClient,
            @Qualifier("logisticsRestClientBuilder") RestClient.Builder restClientBuilder,
            LogisticsXmlParser xmlParser,
            TokenBucketRateLimiter vendorRateLimiter) {
        this.properties = properties;
        this.authorizedHttpClient = authorizedHttpClient;
        this.restClient = restClientBuilder.build();
        this.xmlParser = xmlParser;
        this.vendorRateLimiter = vendorRateLimiter;
    }

    public LogisticsShipmentInfo fetchShipment(String shipmentId) {
        if (shipmentId == null || shipmentId.isBlank()) {
            throw new IllegalArgumentException("shipmentId must not be blank");
        }
        if (properties.getBaseUrl() == null || properties.getBaseUrl().isBlank()) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.NETWORK_ERROR,
                    "Logistics API base URL is not configured");
        }

        String uri = UriComponentsBuilder.fromUriString(properties.getBaseUrl())
                .pathSegment(shipmentId.trim())
                .build()
                .toUriString();

        try {
            String rawXml = authorizedHttpClient.executeWithBearerRetry(token -> {
                    vendorRateLimiter.acquire("logistics");
                    return restClient.get()
                            .uri(uri)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .accept(MediaType.APPLICATION_XML, MediaType.TEXT_XML)
                            .retrieve()
                            .body(String.class);
            });

            return xmlParser.parseShipmentXml(rawXml);
        } catch (LogisticsApiException ex) {
            throw ex;
        } catch (HttpClientErrorException.NotFound ex) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.NOT_FOUND,
                    "Shipment not found: " + shipmentId, ex);
        } catch (HttpClientErrorException.TooManyRequests ex) {
            String retryAfter = ex.getResponseHeaders() == null ? null : ex.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER);
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.RATE_LIMITED,
                    "Logistics API rate limit exceeded" + (retryAfter == null ? "" : "; retry after " + retryAfter + " seconds"), ex);
        } catch (HttpClientErrorException.Unauthorized ex) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.UNAUTHORIZED,
                    "Logistics API rejected OAuth2 token after retry", ex);
        } catch (RestClientResponseException ex) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.HTTP_ERROR,
                    "Logistics API returned HTTP " + ex.getStatusCode().value(), ex);
        } catch (ResourceAccessException ex) {
            if (UpstreamTimeoutDetector.isTimeout(ex)) {
                throw new LogisticsApiException(
                        LogisticsApiException.ErrorType.TIMEOUT,
                        "Logistics API request timed out for shipment " + shipmentId, ex);
            }
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.NETWORK_ERROR,
                    "Logistics API connection failed for shipment " + shipmentId, ex);
        } catch (OAuth2TokenException ex) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.UNAUTHORIZED,
                    "Unable to acquire OAuth2 token for Logistics API", ex);
        }
    }
}
