package io.github.erkutoguz.webhookrelay.inbox;

import io.github.erkutoguz.webhookrelay.config.RelayProperties.SignatureAlgorithm;
import io.github.erkutoguz.webhookrelay.config.RelayProperties.SignatureEncoding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SignatureVerifierTest {

    private static final String SECRET = "test-secret";
    private static final byte[] BODY = "{\"id\":\"evt_123\",\"label\":\"café\"}".getBytes(StandardCharsets.UTF_8);
    private final SignatureVerifier verifier = new SignatureVerifier();

    @Test
    void acceptsUnprefixedHexHmacSha256Signature() {
        assertTrue(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "", signature(SECRET, BODY,
                SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "")));
    }

    @Test
    void requiresExactConfiguredPrefix() {
        String signature = signature(SECRET, BODY, SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "");
        assertTrue(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "sha256=", "sha256=" + signature));
        assertFalse(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "sha256=", signature));
        assertFalse(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "sha256=", "SHA256=" + signature));
        assertFalse(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "sha256=", "sha512=" + signature));
        assertFalse(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "sha256=", " sha256=" + signature));
    }

    @ParameterizedTest
    @EnumSource(SignatureAlgorithm.class)
    void acceptsBothHmacAlgorithmsWithHex(SignatureAlgorithm algorithm) {
        assertTrue(isValid(algorithm, SignatureEncoding.HEX, "", signature(SECRET, BODY, algorithm,
                SignatureEncoding.HEX, "")));
    }

    @ParameterizedTest
    @EnumSource(SignatureEncoding.class)
    void acceptsEveryEncoding(SignatureEncoding encoding) {
        assertTrue(isValid(SignatureAlgorithm.HMAC_SHA256, encoding, "", signature(SECRET, BODY,
                SignatureAlgorithm.HMAC_SHA256, encoding, "")));
    }

    @Test
    void rejectsWrongSecretAndChangedBody() {
        String signature = signature(SECRET, BODY, SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "");
        assertFalse(verifier.isValid("wrong-secret", SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX,
                "", signature, BODY));
        assertFalse(verifier.isValid(SECRET, SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX,
                "", signature, (" " + new String(BODY, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsMissingMalformedAndNullSignatures() {
        assertFalse(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "", ""));
        assertFalse(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "", "not-hex"));
        assertFalse(verifier.isValid(SECRET, SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "", null, BODY));
        assertFalse(verifier.isValid(SECRET, SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "", "00", null));
    }

    @Test
    void rejectsMalformedBase64AndBase64Url() {
        assertFalse(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.BASE64, "", "%%%"));
        assertFalse(isValid(SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.BASE64_URL, "", "%%%"));
    }

    @Test
    void rejectsBlankSecret() {
        String signature = signature(SECRET, BODY, SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "");
        assertFalse(verifier.isValid(" ", SignatureAlgorithm.HMAC_SHA256, SignatureEncoding.HEX, "", signature, BODY));
    }

    private boolean isValid(SignatureAlgorithm algorithm, SignatureEncoding encoding, String prefix, String supplied) {
        return verifier.isValid(SECRET, algorithm, encoding, prefix, supplied, BODY);
    }

    private static String signature(String secret,
                                    byte[] body,
                                    SignatureAlgorithm algorithm,
                                    SignatureEncoding encoding,
                                    String prefix) {
        try {
            Mac mac = Mac.getInstance(algorithm.jcaName());
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithm.jcaName()));
            byte[] digest = mac.doFinal(body);
            String encoded = switch (encoding) {
                case HEX -> HexFormat.of().formatHex(digest);
                case BASE64 -> Base64.getEncoder().encodeToString(digest);
                case BASE64_URL -> Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            };
            return prefix + encoded;
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }
}
