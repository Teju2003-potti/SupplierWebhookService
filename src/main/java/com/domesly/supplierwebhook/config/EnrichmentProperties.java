package com.domesly.supplierwebhook.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.enrichment")
public class EnrichmentProperties {
    private long overallTimeoutMs = 4000;
    private int corePoolSize = 4;
    private int maxPoolSize = 8;
    private int queueCapacity = 50;
    private int batchSize = 20;
    private long staleProcessingTimeoutSeconds = 120;

    public long getOverallTimeoutMs() { return overallTimeoutMs; }
    public void setOverallTimeoutMs(long overallTimeoutMs) { this.overallTimeoutMs = overallTimeoutMs; }

    public int getCorePoolSize() { return corePoolSize; }
    public void setCorePoolSize(int corePoolSize) { this.corePoolSize = corePoolSize; }

    public int getMaxPoolSize() { return maxPoolSize; }
    public void setMaxPoolSize(int maxPoolSize) { this.maxPoolSize = maxPoolSize; }

    public int getQueueCapacity() { return queueCapacity; }
    public void setQueueCapacity(int queueCapacity) { this.queueCapacity = queueCapacity; }

    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }

    public long getStaleProcessingTimeoutSeconds() { return staleProcessingTimeoutSeconds; }
    public void setStaleProcessingTimeoutSeconds(long staleProcessingTimeoutSeconds) {
        this.staleProcessingTimeoutSeconds = staleProcessingTimeoutSeconds;
    }
}
