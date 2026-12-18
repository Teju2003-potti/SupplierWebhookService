package com.domesly.supplierwebhook.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.util.Map;

@Component
@ConfigurationProperties(prefix = "app")
public class TenantProperties {
    private Map<String, String> tenantSecrets;
    public Map<String, String> getTenantSecrets() { return tenantSecrets; }
    public void setTenantSecrets(Map<String, String> tenantSecrets) { this.tenantSecrets = tenantSecrets; }
}
