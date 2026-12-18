package com.domesly.supplierwebhook.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.oauth2")
public class OAuth2ClientProperties {
    private String tokenUri = "http://localhost:8080/mock/oauth/token";
    private String clientId = "demo-client";
    private String clientSecret = "demo-client-secret-change-me";
    private String scope = "webhooks.sync";
    private long connectTimeoutMs = 2000;
    private long readTimeoutMs = 3000;
    private double refreshRatio = 0.20;
    private long minRefreshSkewSeconds = 5;
    private long maxRefreshSkewSeconds = 60;
    private Mock mock = new Mock();

    public String getTokenUri() { return tokenUri; }
    public void setTokenUri(String tokenUri) { this.tokenUri = tokenUri; }

    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }

    public String getClientSecret() { return clientSecret; }
    public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }

    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }

    public long getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(long connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }

    public long getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(long readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }

    public double getRefreshRatio() { return refreshRatio; }
    public void setRefreshRatio(double refreshRatio) { this.refreshRatio = refreshRatio; }

    public long getMinRefreshSkewSeconds() { return minRefreshSkewSeconds; }
    public void setMinRefreshSkewSeconds(long minRefreshSkewSeconds) { this.minRefreshSkewSeconds = minRefreshSkewSeconds; }

    public long getMaxRefreshSkewSeconds() { return maxRefreshSkewSeconds; }
    public void setMaxRefreshSkewSeconds(long maxRefreshSkewSeconds) { this.maxRefreshSkewSeconds = maxRefreshSkewSeconds; }

    public Mock getMock() { return mock; }
    public void setMock(Mock mock) { this.mock = mock; }

    @Override
    public String toString() {
        return "OAuth2ClientProperties{tokenUri='" + tokenUri + "', clientId='" + clientId
                + "', clientSecret='[REDACTED]', scope='" + scope + "'}";
    }

    public static class Mock {
        private boolean enabled = false;
        private long tokenTtlSeconds = 300;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getTokenTtlSeconds() { return tokenTtlSeconds; }
        public void setTokenTtlSeconds(long tokenTtlSeconds) { this.tokenTtlSeconds = tokenTtlSeconds; }
    }
}
