package io.github.erkutoguz.webhookrelay.inbox;

import io.github.erkutoguz.webhookrelay.api.ApiException;
import io.github.erkutoguz.webhookrelay.config.RelayProperties;
import io.github.erkutoguz.webhookrelay.outbox.OutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

@Service
public class WebhookIngestionService {

    private static final Logger log = LoggerFactory.getLogger(WebhookIngestionService.class);

    private final InboxRepository inboxRepository;
    private final OutboxRepository outboxRepository;
    private final RelayProperties relayProperties;
    private final SignatureVerifier signatureVerifier;
    private final JsonMapper jsonMapper;

    public WebhookIngestionService(InboxRepository inboxRepository,
                                   OutboxRepository outboxRepository,
                                   RelayProperties relayProperties,
                                   SignatureVerifier signatureVerifier,
                                   JsonMapper jsonMapper) {
        this.inboxRepository = inboxRepository;
        this.outboxRepository = outboxRepository;
        this.relayProperties = relayProperties;
        this.signatureVerifier = signatureVerifier;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public void ingest(String provider, HttpHeaders headers, byte[] rawBody) {
        String normalizedProvider = provider.toLowerCase(Locale.ROOT);
        RelayProperties.Provider providerConfig = relayProperties.providers().get(normalizedProvider);
        if (providerConfig == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Unknown webhook provider");
        }

        String eventId = headers.getFirst(providerConfig.eventIdHeader());
        if (eventId == null || eventId.isBlank() || eventId.length() > 128) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Webhook event ID must be between 1 and 128 characters");
        }
        if (rawBody == null || rawBody.length == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Webhook body must contain valid JSON");
        }
        String rawPayload = new String(rawBody, StandardCharsets.UTF_8);

        try (MDC.MDCCloseable mdcProvider = MDC.putCloseable("provider", normalizedProvider);
             MDC.MDCCloseable mdcEventId = MDC.putCloseable("eventId", eventId)) {
            String signature = headers.getFirst(providerConfig.signatureHeader());
            if (!signatureVerifier.isValid(
                    providerConfig.secret(),
                    providerConfig.signatureAlgorithm(),
                    providerConfig.signatureEncoding(),
                    providerConfig.signaturePrefix(),
                    signature,
                    rawBody)) {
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

            UUID inboxEventId = UUID.randomUUID();
            boolean inserted = inboxRepository.insertIfNotExist(
                    inboxEventId, normalizedProvider, eventId, rawPayload);
            if (!inserted) {
                log.info("Duplicate webhook ignored: provider={}, eventId={}", normalizedProvider, eventId);
                return;
            }

            for(String targetUrl : providerConfig.targets()) {
                outboxRepository.insert(
                        UUID.randomUUID(),
                        inboxEventId,
                        normalizedProvider,
                        eventId,
                        targetUrl,
                        rawPayload
                );
            }

            log.info("Webhook ingested: provider={}, eventId={}, targetCount={}",
                    normalizedProvider, eventId, providerConfig.targets().size());
        }
    }
}
