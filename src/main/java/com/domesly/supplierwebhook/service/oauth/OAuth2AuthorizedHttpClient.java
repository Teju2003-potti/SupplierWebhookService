package com.domesly.supplierwebhook.service.oauth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;

import java.util.function.Function;

@Component
public class OAuth2AuthorizedHttpClient {
    private static final Logger log = LoggerFactory.getLogger(OAuth2AuthorizedHttpClient.class);

    private final OAuth2TokenService tokenService;

    public OAuth2AuthorizedHttpClient(OAuth2TokenService tokenService) {
        this.tokenService = tokenService;
    }

    /**
     * Executes an upstream HTTP call with a cached Bearer token and retries at most once
     * with a freshly acquired token if the upstream server responds with HTTP 401 Unauthorized.
     */
    public <T> T executeWithBearerRetry(Function<String, T> bearerCall) {
        String token = tokenService.getAccessToken();
        try {
            return bearerCall.apply(token);
        } catch (HttpClientErrorException.Unauthorized unauthorized) {
            log.warn("Upstream API returned HTTP 401 Unauthorized; forcing token refresh and retrying once");
            String freshToken = tokenService.refreshAfterUnauthorized(token);
            return bearerCall.apply(freshToken);
        }
    }
}
