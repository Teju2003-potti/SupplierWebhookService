package com.domesly.supplierwebhook.mock;

import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import com.domesly.supplierwebhook.service.oauth.OAuth2TokenResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SIMULATED OAuth2 Authorization Server endpoint for local development and demo runs
 * when real external OAuth2 credentials are unavailable.
 * Disabled unless {@code app.oauth2.mock.enabled=true}.
 */
@RestController
@RequestMapping("/mock/oauth")
@ConditionalOnProperty(name = "app.oauth2.mock.enabled", havingValue = "true")
public class MockOAuth2Controller {
    private static final Logger log = LoggerFactory.getLogger(MockOAuth2Controller.class);

    private final OAuth2ClientProperties properties;
    private final AtomicLong tokenSequence = new AtomicLong(0);

    public MockOAuth2Controller(OAuth2ClientProperties properties) {
        this.properties = properties;
    }

    @PostMapping(value = "/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> issueToken(@RequestParam MultiValueMap<String, String> form) {
        String grantType = form.getFirst("grant_type");
        String clientId = form.getFirst("client_id");
        String clientSecret = form.getFirst("client_secret");

        if (!"client_credentials".equals(grantType)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "unsupported_grant_type"));
        }
        if (!properties.getClientId().equals(clientId)
                || !properties.getClientSecret().equals(clientSecret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "invalid_client"));
        }

        long seq = tokenSequence.incrementAndGet();
        String simulatedToken = "sim-oauth-token-" + seq + "-" + UUID.randomUUID().toString().substring(0, 8);
        long ttl = properties.getMock().getTokenTtlSeconds();
        log.info("Issued simulated OAuth2 token #{} (ttlSeconds={})", seq, ttl);

        return ResponseEntity.ok(new OAuth2TokenResponse(
                simulatedToken,
                "Bearer",
                ttl,
                properties.getScope()
        ));
    }
}
