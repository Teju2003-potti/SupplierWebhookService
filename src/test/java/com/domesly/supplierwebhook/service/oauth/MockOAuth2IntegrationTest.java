package com.domesly.supplierwebhook.service.oauth;

import com.domesly.supplierwebhook.config.OAuth2ClientProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.retry.poll-interval-ms=60000",
                "app.oauth2.mock.enabled=true",
                "app.oauth2.client-id=integration-client",
                "app.oauth2.client-secret=integration-secret",
                "app.oauth2.mock.token-ttl-seconds=120"
        }
)
class MockOAuth2IntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private OAuth2ClientProperties properties;

    @Autowired
    private OAuth2TokenService tokenService;

    @Test
    void acquiresAndRotatesTokensAgainstLocalMockOAuthEndpoint() {
        properties.setTokenUri("http://localhost:" + port + "/mock/oauth/token");
        tokenService.invalidate();

        String first = tokenService.getAccessToken();
        assertThat(first).startsWith("sim-oauth-token-");
        assertThat(tokenService.getAccessToken()).isEqualTo(first);

        String second = tokenService.refreshAfterUnauthorized(first);
        assertThat(second).startsWith("sim-oauth-token-").isNotEqualTo(first);
    }
}
