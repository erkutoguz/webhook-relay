package io.github.erkutoguz.webhookrelay.inbox;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

@Component
public class SignatureVerifier {

    public boolean isValid(String secret, String signatureHeader, String rawPayload) {
        if (secret == null || secret.isBlank() || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }

        String suppliedHex = signatureHeader.trim();
        if (suppliedHex.regionMatches(true, 0, "sha256=", 0, 7)) {
            suppliedHex = suppliedHex.substring(7);
        }

        try {
            byte[] supplied = HexFormat.of().parseHex(suppliedHex);
            byte[] expected = hmacSha256(secret, rawPayload);
            return MessageDigest.isEqual(expected, supplied);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private byte[] hmacSha256(String secret, String rawPayload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(rawPayload.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("HmacSHA256 is not available", exception);
        }
    }
}
