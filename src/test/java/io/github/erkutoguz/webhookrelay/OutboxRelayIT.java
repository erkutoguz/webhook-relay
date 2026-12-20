package io.github.erkutoguz.webhookrelay;

import com.sun.net.httpserver.HttpServer;
import io.github.erkutoguz.webhookrelay.outbox.OutboxRelayWorker;
import io.github.erkutoguz.webhookrelay.outbox.OutboxRepository;
import io.github.erkutoguz.webhookrelay.outbox.OutboxDispatcher;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "relay.admin.api-key=test-admin-api-key",
        "relay.outbox.scheduler-enabled=false",
        "relay.outbox.max-attempts=2",
        "relay.outbox.base-backoff-seconds=60",
        "relay.outbox.max-backoff-seconds=300"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OutboxRelayIT {

    private static final String PROVIDER = "stripe";
    private static final String EVENT_ID = "evt_outbox_123";
    private static final String BODY = "{\"id\": \"evt_outbox_123\", \"amount\": 42}";
    private static final String ADMIN_API_KEY = "test-admin-api-key";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private OutboxRelayWorker worker;

    @MockitoSpyBean
    private OutboxDispatcher dispatcher;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private MockMvc mockMvc;

    private HttpServer server;
    private final AtomicInteger responseStatus = new AtomicInteger(204);
    private final AtomicReference<String> receivedProvider = new AtomicReference<>();
    private final AtomicReference<String> receivedEventId = new AtomicReference<>();
    private final AtomicReference<String> receivedContentType = new AtomicReference<>();
    private final AtomicReference<String> receivedBody = new AtomicReference<>();
    private final AtomicReference<UUID> lockProbeId = new AtomicReference<>();
    private final AtomicBoolean rowLockedDuringDispatch = new AtomicBoolean();
    private String targetUrl;

    @BeforeEach
    void setUp() throws IOException {
        jdbcTemplate.execute("TRUNCATE TABLE outbox_events, inbox_events CASCADE");
        responseStatus.set(204);
        lockProbeId.set(null);
        rowLockedDuringDispatch.set(false);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            receivedProvider.set(exchange.getRequestHeaders().getFirst("X-Webhook-Provider"));
            receivedEventId.set(exchange.getRequestHeaders().getFirst("X-Webhook-Event-Id"));
            receivedContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            UUID idToProbe = lockProbeId.get();
            if (idToProbe != null) {
                rowLockedDuringDispatch.set(isRowLocked(idToProbe));
            }
            int status = responseStatus.get();
            byte[] response = "failure".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, status == 204 ? -1 : response.length);
            if (status != 204) {
                exchange.getResponseBody().write(response);
            }
            exchange.close();
        });
        server.start();
        targetUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void publishesSuccessfulHttpDeliveryAndForwardsHeadersAndRawJson() {
        UUID id = insertPendingEvent();

        worker.processBatch();

        var row = outboxRow(id);
        assertThat(row.get("status")).isEqualTo("PUBLISHED");
        assertThat(row.get("last_error")).isNull();
        assertThat(receivedProvider.get()).isEqualTo(PROVIDER);
        assertThat(receivedEventId.get()).isEqualTo(EVENT_ID);
        assertThat(receivedContentType.get()).isEqualTo("application/json");
        assertThat(receivedBody.get()).isEqualTo(BODY);
    }

    @Test
    void releasesClaimedRowLockBeforeDispatching() {
        UUID id = insertPendingEvent();
        lockProbeId.set(id);

        worker.processBatch();

        assertThat(rowLockedDuringDispatch.get()).isFalse();
        assertThat(outboxRow(id).get("status")).isEqualTo("PUBLISHED");
    }

    @Test
    void schedulesRetryAfterHttpServerError() {
        responseStatus.set(500);
        UUID id = insertPendingEvent();

        worker.processBatch();

        var row = outboxRow(id);
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(row.get("attempt_count")).isEqualTo(1);
        assertThat((Boolean) row.get("retry_in_future")).isTrue();
        assertThat(row.get("last_error").toString()).contains("500");
    }

    @Test
    void marksEventDeadWhenMaxAttemptsIsReached() {
        responseStatus.set(500);
        UUID id = insertPendingEvent();
        jdbcTemplate.update("UPDATE outbox_events SET attempt_count = 1 WHERE id = ?", id);

        worker.processBatch();

        var row = outboxRow(id);
        assertThat(row.get("status")).isEqualTo("DEAD");
        assertThat(row.get("attempt_count")).isEqualTo(2);
        assertThat(row.get("last_error").toString()).contains("500");
    }

    @Test
    void replaysDeadEventAndPublishesIt() throws Exception {
        UUID id = insertPendingEvent();
        jdbcTemplate.update("UPDATE outbox_events SET status = 'DEAD', attempt_count = 2, last_error = 'failed' WHERE id = ?", id);

        mockMvc.perform(post("/api/v1/outbox/{id}/replay", id).header("X-Admin-Api-Key", ADMIN_API_KEY))
                .andExpect(status().isAccepted());

        var replayedRow = outboxRow(id);
        assertThat(replayedRow.get("status")).isEqualTo("PENDING");
        assertThat(replayedRow.get("attempt_count")).isEqualTo(0);
        assertThat(replayedRow.get("last_error")).isNull();

        worker.processBatch();

        assertThat(outboxRow(id).get("status")).isEqualTo("PUBLISHED");
        assertThat(receivedBody.get()).isEqualTo(BODY);
    }

    @Test
    void replayReturnsNotFoundForMissingOrNonDeadEvents() throws Exception {
        UUID pendingId = insertPendingEvent("evt_pending");
        UUID publishedId = insertPendingEvent("evt_published");
        jdbcTemplate.update("UPDATE outbox_events SET status = 'PUBLISHED' WHERE id = ?", publishedId);

        mockMvc.perform(post("/api/v1/outbox/{id}/replay", UUID.randomUUID()).header("X-Admin-Api-Key", ADMIN_API_KEY))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/outbox/{id}/replay", pendingId).header("X-Admin-Api-Key", ADMIN_API_KEY))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/outbox/{id}/replay", publishedId).header("X-Admin-Api-Key", ADMIN_API_KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void concurrentReplayAwakesDeadEventOnlyOnce() throws Exception {
        UUID id = insertPendingEvent("evt_concurrent_replay");
        jdbcTemplate.update("UPDATE outbox_events SET status = 'DEAD', attempt_count = 2, last_error = 'failed' WHERE id = ?", id);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = executor.submit(() -> replayConcurrently(id, ready, start));
            Future<Integer> second = executor.submit(() -> replayConcurrently(id, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(java.util.List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(202, 404);
            var row = outboxRow(id);
            assertThat(row.get("status")).isEqualTo("PENDING");
            assertThat(row.get("attempt_count")).isEqualTo(0);
            assertThat(row.get("last_error")).isNull();
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void concurrentWorkersDispatchClaimedEventOnlyOnce() throws Exception {
        UUID id = insertPendingEvent();
        CountDownLatch dispatchEntered = new CountDownLatch(1);
        CountDownLatch allowDispatch = new CountDownLatch(1);
        AtomicInteger dispatchCount = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            doAnswer(invocation -> {
                dispatchCount.incrementAndGet();
                dispatchEntered.countDown();
                await(allowDispatch);
                return null;
            }).when(dispatcher).dispatch(org.mockito.ArgumentMatchers.any());
            Future<?> firstWorker = executor.submit(worker::processBatch);
            assertThat(dispatchEntered.await(5, TimeUnit.SECONDS)).isTrue();

            Future<?> secondWorker = executor.submit(worker::processBatch);
            secondWorker.get(5, TimeUnit.SECONDS);
            assertThat(dispatchCount).hasValue(1);
            assertThat(outboxRow(id).get("status")).isEqualTo("PROCESSING");

            allowDispatch.countDown();
            firstWorker.get(5, TimeUnit.SECONDS);
            assertThat(dispatchCount).hasValue(1);
            assertThat(outboxRow(id).get("status")).isEqualTo("PUBLISHED");
        } finally {
            allowDispatch.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void rowClaimLockIsReleasedAfterRollback() throws Exception {
        UUID id = insertPendingEvent();
        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch rollback = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> firstTransaction = executor.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                assertThat(outboxRepository.claimPendingBatch(1, Duration.ofMinutes(1), UUID.randomUUID()))
                        .extracting(event -> event.id()).contains(id);
                claimed.countDown();
                await(rollback);
                status.setRollbackOnly();
            }));
            assertThat(claimed.await(5, TimeUnit.SECONDS)).isTrue();
            var secondClaim = transactionTemplate.execute(status -> outboxRepository.claimPendingBatch(
                    1, Duration.ofMinutes(1), UUID.randomUUID()));
            assertThat(secondClaim).isEmpty();
            rollback.countDown();
            firstTransaction.get(5, TimeUnit.SECONDS);
            var recoveredClaim = transactionTemplate.execute(status -> outboxRepository.claimPendingBatch(
                    1, Duration.ofMinutes(1), UUID.randomUUID()));
            assertThat(recoveredClaim).extracting(event -> event.id()).containsExactly(id);
        } finally {
            rollback.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for latch");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    private int replayConcurrently(UUID id, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Timed out waiting to start concurrent replay");
        }
        return mockMvc.perform(post("/api/v1/outbox/{id}/replay", id).header("X-Admin-Api-Key", ADMIN_API_KEY))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void listsOnlyDeadEventsInNewestFirstOrder() throws Exception {
        UUID olderDeadId = insertPendingEvent("evt_dead_older");
        UUID middleDeadId = insertPendingEvent("evt_dead_middle");
        UUID newerDeadId = insertPendingEvent("evt_dead_newer");
        UUID pendingId = insertPendingEvent("evt_pending");
        jdbcTemplate.update("UPDATE outbox_events SET status = 'DEAD', created_at = NOW() - INTERVAL '1 minute' WHERE id = ?", olderDeadId);
        jdbcTemplate.update("UPDATE outbox_events SET status = 'DEAD', created_at = NOW() - INTERVAL '30 seconds' WHERE id = ?", middleDeadId);
        jdbcTemplate.update("UPDATE outbox_events SET status = 'DEAD', created_at = NOW() WHERE id = ?", newerDeadId);

        mockMvc.perform(get("/api/v1/outbox/dead").header("X-Admin-Api-Key", ADMIN_API_KEY)
                        .queryParam("page", "0").queryParam("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", org.hamcrest.Matchers.hasSize(2)))
                .andExpect(jsonPath("$.content[0].id").value(newerDeadId.toString()))
                .andExpect(jsonPath("$.content[1].id").value(middleDeadId.toString()))
                .andExpect(jsonPath("$.content[*].status", org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("DEAD"))))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2));

        mockMvc.perform(get("/api/v1/outbox/dead").header("X-Admin-Api-Key", ADMIN_API_KEY)
                        .queryParam("page", "1").queryParam("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", org.hamcrest.Matchers.hasSize(1)))
                .andExpect(jsonPath("$.content[0].id").value(olderDeadId.toString()));
        assertThat(outboxRow(pendingId).get("status")).isEqualTo("PENDING");
    }

    @Test
    void outboxEndpointsRejectMissingOrIncorrectAdminApiKey() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/outbox/dead").queryParam("page", "0").queryParam("size", "2"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/outbox/dead").header("X-Admin-Api-Key", "wrong-key")
                        .queryParam("page", "0").queryParam("size", "2"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/outbox/{id}/replay", id))
                .andExpect(status().isUnauthorized());
    }

    private UUID insertPendingEvent() {
        return insertPendingEvent(EVENT_ID);
    }

    private UUID insertPendingEvent(String eventId) {
        UUID inboxEventId = UUID.randomUUID();
        UUID outboxEventId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO inbox_events (id, provider, event_id, payload) VALUES (?, ?, ?, ?::jsonb)",
                inboxEventId, PROVIDER, eventId, BODY);
        outboxRepository.insert(outboxEventId, inboxEventId, PROVIDER, eventId, targetUrl, BODY);
        return outboxEventId;
    }

    private java.util.Map<String, Object> outboxRow(UUID id) {
        return jdbcTemplate.queryForMap("""
                SELECT status, attempt_count, last_error, next_retry_at > NOW() AS retry_in_future
                FROM outbox_events WHERE id = ?
                """, id);
    }

    private boolean isRowLocked(UUID id) {
        try {
            jdbcTemplate.queryForObject(
                    "SELECT id FROM outbox_events WHERE id = ? FOR UPDATE NOWAIT", UUID.class, id);
            return false;
        } catch (DataAccessException exception) {
            Throwable cause = exception.getMostSpecificCause();
            return cause instanceof SQLException sqlException
                    && "55P03".equals(sqlException.getSQLState());
        }
    }
}
