package io.github.erkutoguz.webhookrelay.outbox;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Repository
public class OutboxRepository {

    private final JdbcClient client;
    public OutboxRepository(JdbcClient client) {
        this.client = client;
    }

    public void insert(UUID id, UUID inboxEventId, String provider, String eventId,
                       String targetUrl, String payload) {
        client.sql("""
                INSERT INTO outbox_events (id, inbox_event_id, provider, event_id, target_url, payload, status, attempt_count, next_retry_at)
                VALUES (:id, :inboxEventId, :provider, :eventId, :targetUrl, :payload::jsonb, :status, 0, NOW())
                """)
                .param("id", id)
                .param("inboxEventId", inboxEventId)
                .param("provider", provider)
                .param("eventId", eventId)
                .param("targetUrl", targetUrl)
                .param("payload", payload)
                .param("status", OutboxEvent.STATUS_PENDING)
                .update();
    }

    public List<OutboxEvent> claimPendingBatch(int batchSize) {
        return client.sql("""
                SELECT id, inbox_event_id, provider, event_id,
                       target_url, payload::text AS payload,
                       status, attempt_count, next_retry_at, last_error, created_at
                FROM outbox_events
                WHERE status = :status
                  AND next_retry_at <= NOW()
                ORDER BY next_retry_at
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
                """)
                .param("status", OutboxEvent.STATUS_PENDING)
                .param("limit", batchSize)
                .query(OutboxEvent.class)
                .list();
    }

    public List<OutboxEvent> findDeadEvents(int limit, long offset) {
        return client.sql("""
                SELECT id, inbox_event_id, provider, event_id,
                       target_url, payload::text AS payload,
                       status, attempt_count, next_retry_at, last_error, created_at
                FROM outbox_events
                WHERE status = :status
                ORDER BY created_at DESC
                LIMIT :limit
                OFFSET :offset
                """)
                .param("status", OutboxEvent.STATUS_DEAD)
                .param("limit", limit)
                .param("offset", offset)
                .query(OutboxEvent.class)
                .list();
    }

    public long countDeadEvents() {
        return client.sql("SELECT COUNT(*) FROM outbox_events WHERE status = :status")
                .param("status", OutboxEvent.STATUS_DEAD)
                .query(Long.class)
                .single();
    }

    public void markPublished(UUID id) {
        client.sql("""
                UPDATE outbox_events
                SET status = :status,
                    last_error = NULL
                WHERE id = :id
                """)
                .param("id", id)
                .param("status", OutboxEvent.STATUS_PUBLISHED)
                .update();
    }

    public void markForRetry(UUID id, int attemptCount, Instant nextRetryAt, String lastError) {
        client.sql("""
                UPDATE outbox_events
                SET status = :status,
                    attempt_count = :attemptCount,
                    next_retry_at = :nextRetryAt,
                    last_error = :lastError
                WHERE id = :id
                """)
                .param("id", id)
                .param("status", OutboxEvent.STATUS_PENDING)
                .param("attemptCount", attemptCount)
                .param("nextRetryAt", OffsetDateTime.ofInstant(nextRetryAt, ZoneOffset.UTC))
                .param("lastError", lastError)
                .update();
    }

    public void markDead(UUID id, int attemptCount, String lastError) {
        client.sql("""
                UPDATE outbox_events
                SET status = :status,
                    attempt_count = :attemptCount,
                    last_error = :lastError
                WHERE id = :id
                """)
                .param("id", id)
                .param("status", OutboxEvent.STATUS_DEAD)
                .param("attemptCount", attemptCount)
                .param("lastError", lastError)
                .update();
    }

    public boolean awakeDeadEvent(UUID id) {
        int rowsAffected = client.sql("""
                UPDATE outbox_events
                SET status = :pending,
                    attempt_count = 0,
                    next_retry_at = NOW(),
                    last_error = NULL
                WHERE id = :id
                  AND status = :dead
                """)
                .param("id", id)
                .param("pending", OutboxEvent.STATUS_PENDING)
                .param("dead", OutboxEvent.STATUS_DEAD)
                .update();

        return rowsAffected == 1;
    }

}
