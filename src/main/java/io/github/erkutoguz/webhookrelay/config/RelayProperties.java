package io.github.erkutoguz.webhookrelay.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "relay")
public record RelayProperties(Map<String, Provider> providers) {

    public RelayProperties {
        providers = providers == null ? Map.of() : Map.copyOf(providers);
    }

    public record Provider(
            String secret,
            String eventIdHeader,
            String signatureHeader,
            List<String> targets
    ) {
        public Provider {
            targets = targets == null ? List.of() : List.copyOf(targets);
        }
    }
}
