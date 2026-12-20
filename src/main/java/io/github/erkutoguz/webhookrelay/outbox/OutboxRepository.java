package io.github.erkutoguz.webhookrelay.outbox;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Duration;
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

    public List<OutboxEvent> claimPendingBatch(int batchSize, Duration lease, UUID claimToken) {
        return client.sql("""
                WITH candidates AS (
                    SELECT id
                    FROM outbox_events
                    WHERE (status = :pending AND next_retry_at <= NOW())
                       OR (status = :processing AND lease_until <= NOW())
                    ORDER BY next_retry_at
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_events o
                SET status = :processing,
                    attempt_count = o.attempt_count + 1,
                    lease_until = NOW() + (:leaseSeconds * INTERVAL '1 second'),
                    claim_token = :claimToken
                FROM candidates
                WHERE o.id = candidates.id
                RETURNING o.id, o.inbox_event_id, o.provider, o.event_id,
                          o.target_url, o.payload::text AS payload,
                          o.status, o.attempt_count, o.next_retry_at,
                          o.claim_token, o.last_error, o.created_at
                """)
                .param("pending", OutboxEvent.STATUS_PENDING)
                .param("processing", OutboxEvent.STATUS_PROCESSING)
                .param("limit", batchSize)
                .param("leaseSeconds", lease.toSeconds())
                .param("claimToken", claimToken)
                .query(OutboxEvent.class)
                .list();
    }

    public List<OutboxEvent> findDeadEvents(int limit, long offset) {
        return client.sql("""
                SELECT id, inbox_event_id, provider, event_id,
                       target_url, payload::text AS payload,
                       status, attempt_count, next_retry_at, claim_token, last_error, created_at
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

    public boolean markPublished(UUID id, UUID claimToken) {
        return client.sql("""
                UPDATE outbox_events
                SET status = :status,
                    last_error = NULL,
                    published_at = NOW(),
                    lease_until = NULL,
                    claim_token = NULL
                WHERE id = :id
                  AND status = :processing
                  AND claim_token = :claimToken
                """)
                .param("id", id)
                .param("status", OutboxEvent.STATUS_PUBLISHED)
                .param("processing", OutboxEvent.STATUS_PROCESSING)
                .param("claimToken", claimToken)
                .update() == 1;
    }

    public boolean markForRetry(UUID id, UUID claimToken, Instant nextRetryAt, String lastError) {
        return client.sql("""
                UPDATE outbox_events
                SET status = :status,
                    next_retry_at = :nextRetryAt,
                    last_error = :lastError,
                    lease_until = NULL,
                    claim_token = NULL
                WHERE id = :id
                  AND status = :processing
                  AND claim_token = :claimToken
                """)
                .param("id", id)
                .param("status", OutboxEvent.STATUS_PENDING)
                .param("nextRetryAt", OffsetDateTime.ofInstant(nextRetryAt, ZoneOffset.UTC))
                .param("lastError", lastError)
                .param("processing", OutboxEvent.STATUS_PROCESSING)
                .param("claimToken", claimToken)
                .update() == 1;
    }

    public boolean markDead(UUID id, UUID claimToken, String lastError) {
        return client.sql("""
                UPDATE outbox_events
                SET status = :status,
                    last_error = :lastError,
                    lease_until = NULL,
                    claim_token = NULL
                WHERE id = :id
                  AND status = :processing
                  AND claim_token = :claimToken
                """)
                .param("id", id)
                .param("status", OutboxEvent.STATUS_DEAD)
                .param("lastError", lastError)
                .param("processing", OutboxEvent.STATUS_PROCESSING)
                .param("claimToken", claimToken)
                .update() == 1;
    }

    public boolean awakeDeadEvent(UUID id) {
        int rowsAffected = client.sql("""
                UPDATE outbox_events
                SET status = :pending,
                    attempt_count = 0,
                    next_retry_at = NOW(),
                    last_error = NULL,
                    lease_until = NULL,
                    claim_token = NULL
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
