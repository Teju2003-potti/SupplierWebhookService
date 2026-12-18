package com.domesly.supplierwebhook.service.oauth;

import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class OAuth2TokenClient {
    private final OAuth2ClientProperties properties;
    private final RestClient restClient;

    public OAuth2TokenClient(
            OAuth2ClientProperties properties,
            @Qualifier("oauthRestClientBuilder") RestClient.Builder restClientBuilder) {
        this.properties = properties;
        this.restClient = restClientBuilder.build();
    }

    public OAuth2TokenResponse fetchClientCredentialsToken() {
        if (properties.getTokenUri() == null || properties.getTokenUri().isBlank()) {
            throw new OAuth2TokenException("OAuth2 token URI is not configured");
        }
        if (properties.getClientId() == null || properties.getClientId().isBlank()
                || properties.getClientSecret() == null || properties.getClientSecret().isBlank()) {
            throw new OAuth2TokenException("OAuth2 client credentials are not configured");
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", properties.getClientId());
        form.add("client_secret", properties.getClientSecret());
        if (properties.getScope() != null && !properties.getScope().isBlank()) {
            form.add("scope", properties.getScope());
        }

        try {
            OAuth2TokenResponse response = restClient.post()
                    .uri(properties.getTokenUri())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(OAuth2TokenResponse.class);

            if (response == null || response.accessToken() == null || response.accessToken().isBlank()) {
                throw new OAuth2TokenException("OAuth2 token endpoint returned an empty access token");
            }
            if (response.expiresIn() <= 0) {
                throw new OAuth2TokenException("OAuth2 token endpoint returned invalid expires_in: " + response.expiresIn());
            }
            return response;
        } catch (OAuth2TokenException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new OAuth2TokenException("Failed to acquire OAuth2 access token from token endpoint", ex);
        }
    }
}
