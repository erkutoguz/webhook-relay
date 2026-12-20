package io.github.erkutoguz.webhookrelay.outbox;

import io.github.erkutoguz.webhookrelay.config.RelayProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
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
    @Transactional
    public void processBatch() {
        List<OutboxEvent> events = outboxRepository.claimPendingBatch(config.batchSize());
        if (events.isEmpty()) {
            return;
        }

        for (OutboxEvent event : events) {
            try {
                outboxDispatcher.dispatch(event);
            } catch (RuntimeException ex) {
                int nextAttempt = event.attemptCount() + 1;
                String error = errorMessage(ex);
                if (nextAttempt >= config.maxAttempts()) {
                    outboxRepository.markDead(event.id(), nextAttempt, error);
                    log.info("Marked outbox event {} as dead after {} attempts", event.id(), nextAttempt);
                } else {
                    Instant nextRetryAt = BackoffCalculator.nextRetryAt(
                            Instant.now(),
                            nextAttempt,
                            config.baseBackoffSeconds(),
                            config.maxBackoffSeconds(),
                            ThreadLocalRandom.current()::nextDouble
                    );
                    outboxRepository.markForRetry(event.id(), nextAttempt, nextRetryAt, error);
                    log.info("Scheduled outbox event {} for retry at {} after attempt {}",
                            event.id(), nextRetryAt, nextAttempt);
                }
                continue;
            }

            outboxRepository.markPublished(event.id());
            log.info("Published outbox event {} for target {}", event.id(), event.targetUrl());
        }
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
