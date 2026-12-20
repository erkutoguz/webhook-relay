package io.github.erkutoguz.webhookrelay.inbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SignatureVerifierTest {

    private static final String SECRET = "test-secret";
    private static final String BODY = "{\"id\":\"evt_123\"}";
    private final SignatureVerifier verifier = new SignatureVerifier();

    @Test
    void acceptsRawHexHmacSha256Signature() {
        assertTrue(verifier.isValid(SECRET, signature(SECRET, BODY), BODY));
    }

    @Test
    void acceptsSha256PrefixedSignature() {
        assertTrue(verifier.isValid(SECRET, "sha256=" + signature(SECRET, BODY), BODY));
    }

    @Test
    void rejectsWrongSecret() {
        assertFalse(verifier.isValid("wrong-secret", signature(SECRET, BODY), BODY));
    }

    @Test
    void rejectsChangedBody() {
        assertFalse(verifier.isValid(SECRET, signature(SECRET, BODY), BODY + " "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-hex"})
    void rejectsMissingOrMalformedSignature(String supplied) {
        assertFalse(verifier.isValid(SECRET, supplied, BODY));
    }

    @Test
    void rejectsNullSignature() {
        assertFalse(verifier.isValid(SECRET, null, BODY));
    }

    private static String signature(String secret, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }
}
