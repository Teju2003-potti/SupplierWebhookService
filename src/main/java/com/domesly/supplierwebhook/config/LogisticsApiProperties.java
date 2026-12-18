package com.domesly.supplierwebhook.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.logistics-api")
public class LogisticsApiProperties {
    private String baseUrl = "http://localhost:8080/mock/logistics";
    private long connectTimeoutMs = 2000;
    private long readTimeoutMs = 3000;
    private Mock mock = new Mock();

    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }

    public long getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(long connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }

    public long getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(long readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }

    public Mock getMock() { return mock; }
    public void setMock(Mock mock) { this.mock = mock; }

    public static class Mock {
        private boolean enabled = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }
}
