package io.github.erkutoguz.webhookrelay.inbox;

import io.github.erkutoguz.webhookrelay.config.RelayProperties.SignatureAlgorithm;
import io.github.erkutoguz.webhookrelay.config.RelayProperties.SignatureEncoding;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;

@Component
public class SignatureVerifier {

    public boolean isValid(String secret,
                           SignatureAlgorithm algorithm,
                           SignatureEncoding encoding,
                           String signaturePrefix,
                           String signatureHeader,
                           byte[] rawPayload) {
        if (secret == null || secret.isBlank() || algorithm == null || encoding == null
                || signatureHeader == null || signatureHeader.isBlank() || rawPayload == null) {
            return false;
        }

        String suppliedValue = signatureHeader;
        String prefix = signaturePrefix == null ? "" : signaturePrefix;
        if (!prefix.isEmpty()) {
            if (!suppliedValue.startsWith(prefix)) {
                return false;
            }
            suppliedValue = suppliedValue.substring(prefix.length());
            if (suppliedValue.isEmpty()) {
                return false;
            }
        }

        try {
            byte[] supplied = decode(suppliedValue, encoding);
            byte[] expected = hmac(secret, algorithm, rawPayload);
            return MessageDigest.isEqual(expected, supplied);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private byte[] decode(String value, SignatureEncoding encoding) {
        return switch (encoding) {
            case HEX -> HexFormat.of().parseHex(value);
            case BASE64 -> Base64.getDecoder().decode(value);
            case BASE64_URL -> Base64.getUrlDecoder().decode(value);
        };
    }

    private byte[] hmac(String secret, SignatureAlgorithm algorithm, byte[] rawPayload) {
        try {
            Mac mac = Mac.getInstance(algorithm.jcaName());
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithm.jcaName()));
            return mac.doFinal(rawPayload);
        } catch (Exception exception) {
            throw new IllegalStateException(algorithm.jcaName() + " is not available", exception);
        }
    }
}
