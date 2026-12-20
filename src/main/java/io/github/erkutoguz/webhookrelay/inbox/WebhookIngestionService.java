package io.github.erkutoguz.webhookrelay.inbox;

import io.github.erkutoguz.webhookrelay.api.ApiException;
import io.github.erkutoguz.webhookrelay.config.RelayProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Locale;
import java.util.UUID;

@Service
public class WebhookIngestionService {

    private static final Logger log = LoggerFactory.getLogger(WebhookIngestionService.class);

    private final InboxRepository inboxRepository;
    private final RelayProperties relayProperties;
    private final SignatureVerifier signatureVerifier;
    private final JsonMapper jsonMapper;

    public WebhookIngestionService(InboxRepository inboxRepository,
                                   RelayProperties relayProperties,
                                   SignatureVerifier signatureVerifier,
                                   JsonMapper jsonMapper) {
        this.inboxRepository = inboxRepository;
        this.relayProperties = relayProperties;
        this.signatureVerifier = signatureVerifier;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public void ingest(String provider, HttpHeaders headers, String rawPayload) {
        String normalizedProvider = provider.toLowerCase(Locale.ROOT);
        RelayProperties.Provider providerConfig = relayProperties.providers().get(normalizedProvider);
        if (providerConfig == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Unknown webhook provider");
        }

        String eventId = headers.getFirst(providerConfig.eventIdHeader());
        if (eventId == null || eventId.isBlank() || eventId.length() > 128) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Webhook event ID must be between 1 and 128 characters");
        }

        String signature = headers.getFirst(providerConfig.signatureHeader());
        if (!signatureVerifier.isValid(providerConfig.secret(), signature, rawPayload)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid webhook signature");
        }

        try {
            JsonNode parsedPayload = jsonMapper.readTree(rawPayload);
            if (parsedPayload == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Webhook body must contain valid JSON");
            }
        } catch (JacksonException | IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Webhook body must contain valid JSON");
        }

        boolean inserted = inboxRepository.insertIfNotExist(
                UUID.randomUUID(), normalizedProvider, eventId, rawPayload);
        if (!inserted) {
            log.info("Duplicate webhook ignored: provider={}, eventId={}", normalizedProvider, eventId);
        }
    }
}
