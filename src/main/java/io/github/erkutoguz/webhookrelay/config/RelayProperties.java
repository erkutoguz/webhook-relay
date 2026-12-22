package io.github.erkutoguz.webhookrelay.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "relay")
public record RelayProperties(
        Map<String, Provider> providers,
        OutboxConfig outbox,
        AdminConfig admin
) {
    public RelayProperties {
        providers = providers == null ? Map.of() : Map.copyOf(providers);
        outbox = outbox == null ? OutboxConfig.defaults() : outbox;
        admin = admin == null ? new AdminConfig("") : admin;
    }

    public record Provider(
            String secret,
            String eventIdHeader,
            String signatureHeader,
            List<String> targets,
            SignatureAlgorithm signatureAlgorithm,
            SignatureEncoding signatureEncoding,
            String signaturePrefix
    ) {
        public Provider {
            targets = targets == null ? List.of() : List.copyOf(targets);
            signatureAlgorithm = signatureAlgorithm == null ? SignatureAlgorithm.HMAC_SHA256 : signatureAlgorithm;
            signatureEncoding = signatureEncoding == null ? SignatureEncoding.HEX : signatureEncoding;
            signaturePrefix = signaturePrefix == null ? "" : signaturePrefix;
        }
    }

    public enum SignatureAlgorithm {
        HMAC_SHA256("HmacSHA256"),
        HMAC_SHA512("HmacSHA512");

        private final String jcaName;

        SignatureAlgorithm(String jcaName) {
            this.jcaName = jcaName;
        }

        public String jcaName() {
            return jcaName;
        }
    }

    public enum SignatureEncoding {
        HEX,
        BASE64,
        BASE64_URL
    }

    public record OutboxConfig(
            int maxAttempts,
            int batchSize,
            long pollIntervalMs,
            long baseBackoffSeconds,
            long maxBackoffSeconds,
            int connectTimeoutMs,
            int readTimeoutMs
    ) {
        public static OutboxConfig defaults() {
            return new OutboxConfig(5, 50, 2_000, 5, 300, 3_000, 5_000);
        }
    }

    public record AdminConfig(String apiKey) {
        public AdminConfig {
            apiKey = apiKey == null ? "" : apiKey;
        }
    }
}
