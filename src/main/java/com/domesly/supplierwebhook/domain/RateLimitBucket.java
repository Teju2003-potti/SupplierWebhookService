package com.domesly.supplierwebhook.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "webhook_rate_limit", uniqueConstraints =
        @UniqueConstraint(name = "uk_rate_limit_tenant", columnNames = "tenant_id"))
public class RateLimitBucket {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false, unique = true, length = 120)
    private String tenantId;

    @Column(name = "window_start", nullable = false)
    private Instant windowStart;

    @Column(name = "request_count", nullable = false)
    private int requestCount;

    protected RateLimitBucket() {}

    public RateLimitBucket(String tenantId, Instant windowStart) {
        this.tenantId = tenantId;
        this.windowStart = windowStart;
        this.requestCount = 0;
    }

    public String getTenantId() { return tenantId; }
    public Instant getWindowStart() { return windowStart; }
    public int getRequestCount() { return requestCount; }
    public void setWindowStart(Instant windowStart) { this.windowStart = windowStart; }
    public void setRequestCount(int requestCount) { this.requestCount = requestCount; }
}
