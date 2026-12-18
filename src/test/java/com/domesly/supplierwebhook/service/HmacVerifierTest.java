package com.domesly.supplierwebhook.service;

import org.junit.jupiter.api.Test;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

class HmacVerifierTest {
    private final HmacVerifier verifier = new HmacVerifier();
    @Test void acceptsCorrectSignature() throws Exception {
        String body = "{\"type\":\"inventory.updated\"}";
        String secret = "test-secret";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        assertTrue(verifier.isValid(body, "sha256=" + signature, secret));
    }
    @Test void rejectsIncorrectSignature() {
        assertFalse(verifier.isValid("{}", "sha256=bad", "test-secret"));
    }
}
