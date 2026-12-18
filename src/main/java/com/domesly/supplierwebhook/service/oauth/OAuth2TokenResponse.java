package com.domesly.supplierwebhook.service.oauth;

import com.fasterxml.jackson.annotation.JsonProperty;

public record OAuth2TokenResponse(
        @JsonProperty("access_token") String accessToken,
        @JsonProperty("token_type") String tokenType,
        @JsonProperty("expires_in") long expiresIn,
        @JsonProperty("scope") String scope
) {
    @Override
    public String toString() {
        return "OAuth2TokenResponse{accessToken='[REDACTED]', tokenType='" + tokenType
                + "', expiresIn=" + expiresIn + ", scope='" + scope + "'}";
    }
}
