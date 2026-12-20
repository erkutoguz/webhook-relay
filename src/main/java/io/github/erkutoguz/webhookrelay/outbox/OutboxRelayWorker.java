package io.github.erkutoguz.webhookrelay.outbox;

import io.github.erkutoguz.webhookrelay.config.RelayProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Component
public class OutboxRelayWorker {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayWorker.class);
    private static final int MAX_ERROR_LENGTH = 1_000;

    private final OutboxRepository outboxRepository;
    private final OutboxDispatcher outboxDispatcher;
    private final RelayProperties.OutboxConfig config;

    public OutboxRelayWorker(OutboxRepository outboxRepository,
                             OutboxDispatcher outboxDispatcher,
                             RelayProperties relayProperties) {
        this.outboxRepository = outboxRepository;
        this.outboxDispatcher = outboxDispatcher;
        this.config = relayProperties.outbox();
    }


    @Scheduled(fixedDelayString = "${relay.outbox.poll-interval-ms}")
    public void processBatch() {
        UUID claimToken = UUID.randomUUID();
        List<OutboxEvent> events = outboxRepository.claimPendingBatch(
                config.batchSize(), claimLease(), claimToken);
        if (events.isEmpty()) {
            return;
        }

        for (OutboxEvent event : events) {
            try (MDC.MDCCloseable provider = MDC.putCloseable("provider", event.provider());
                 MDC.MDCCloseable eventId = MDC.putCloseable("eventId", event.eventId());
                 MDC.MDCCloseable outboxId = MDC.putCloseable("outboxId", event.id().toString())) {
                try {
                    outboxDispatcher.dispatch(event);
                } catch (RuntimeException ex) {
                    int attempt = event.attemptCount();
                    String error = errorMessage(ex);
                    if (attempt >= config.maxAttempts()) {
                        if (outboxRepository.markDead(event.id(), claimToken, error)) {
                            log.info("Marked outbox event {} as dead after {} attempts", event.id(), attempt);
                        }
                    } else {
                        Instant nextRetryAt = BackoffCalculator.nextRetryAt(
                                Instant.now(),
                                attempt,
                                config.baseBackoffSeconds(),
                                config.maxBackoffSeconds(),
                                ThreadLocalRandom.current()::nextDouble
                        );
                        if (outboxRepository.markForRetry(event.id(), claimToken, nextRetryAt, error)) {
                            log.info("Scheduled outbox event {} for retry at {} after attempt {}",
                                    event.id(), nextRetryAt, attempt);
                        }
                    }
                    continue;
                }

                if (outboxRepository.markPublished(event.id(), claimToken)) {
                    log.info("Published outbox event {} for target {}", event.id(), event.targetUrl());
                }
            }
        }
    }

    private Duration claimLease() {
        long maxBatchDispatchMs = (long) config.batchSize()
                * (config.connectTimeoutMs() + (long) config.readTimeoutMs());
        return Duration.ofMillis(Math.max(60_000, maxBatchDispatchMs + 30_000));
    }

    private static String errorMessage(RuntimeException ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            message = ex.getClass().getSimpleName();
        }
        return message.length() <= MAX_ERROR_LENGTH
                ? message
                : message.substring(0, MAX_ERROR_LENGTH);
    }
}
