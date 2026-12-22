package io.github.erkutoguz.webhookrelay.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ProviderSecretStartupLogger {

    private static final Logger log = LoggerFactory.getLogger(ProviderSecretStartupLogger.class);

    public ProviderSecretStartupLogger(RelayProperties relayProperties) {
        relayProperties.providers().forEach((providerName, provider) -> {
            if (provider.secret() == null || provider.secret().isBlank()) {
                log.warn("Webhook provider '{}' has no configured secret; requests will be rejected", providerName);
            }
        });
    }
}
