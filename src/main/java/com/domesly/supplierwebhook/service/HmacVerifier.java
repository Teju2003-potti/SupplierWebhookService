package com.domesly.supplierwebhook.service;

import org.springframework.stereotype.Component;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

@Component
public class HmacVerifier {
    public boolean isValid(String rawBody, String suppliedSignature, String secret) {
        if (rawBody == null || suppliedSignature == null || secret == null || secret.isBlank()) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal(rawBody.getBytes(StandardCharsets.UTF_8)));
            String normalized = suppliedSignature.startsWith("sha256=")
                    ? suppliedSignature.substring(7) : suppliedSignature;
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    normalized.toLowerCase().getBytes(StandardCharsets.US_ASCII));
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to calculate webhook signature", ex);
        }
    }
}
