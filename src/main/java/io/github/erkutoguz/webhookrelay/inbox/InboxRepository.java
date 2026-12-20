package io.github.erkutoguz.webhookrelay.inbox;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class InboxRepository {

    private final JdbcClient client;
    public InboxRepository(JdbcClient client) {
        this.client = client;
    }

    public boolean insertIfNotExist(UUID id, String provider, String eventId, String rawPayload) {
        int rowsAffected = client.sql("""
                INSERT INTO inbox_events (id, provider, event_id, payload)
                VALUES (:id, :provider, :eventId, :payload::jsonb)
                ON CONFLICT (provider, event_id) DO NOTHING
        """)
                .param("id", id)
                .param("provider", provider)
                .param("eventId", eventId)
                .param("payload", rawPayload)
                .update();

        return rowsAffected == 1;
    }
}
