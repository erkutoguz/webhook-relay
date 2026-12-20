package io.github.erkutoguz.webhookrelay.outbox;

import java.time.Instant;
import java.util.UUID;

public record OutboxEvent(
        UUID id,
        UUID inboxEventId,
        String provider,
        String eventId,
        String targetUrl,
        String payload,
        String status,
        int attemptCount,
        Instant nextRetryAt,
        UUID claimToken,
        String lastError,
        Instant createdAt
) {
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_DEAD = "DEAD";

    public boolean canRetry(int maxAttempts) {
        return attemptCount < maxAttempts;
    }
}
