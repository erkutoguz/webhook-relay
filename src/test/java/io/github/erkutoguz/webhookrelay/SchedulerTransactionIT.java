package io.github.erkutoguz.webhookrelay;

import io.github.erkutoguz.webhookrelay.outbox.OutboxDispatcher;
import io.github.erkutoguz.webhookrelay.outbox.OutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(properties = {
        "relay.outbox.scheduler-enabled=true",
        "relay.outbox.poll-interval-ms=50"
})
@Import(TestcontainersConfiguration.class)
class SchedulerTransactionIT {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboxRepository outboxRepository;

    @MockitoSpyBean
    private OutboxDispatcher dispatcher;

    @BeforeEach
    void clearTables() {
        jdbcTemplate.execute("TRUNCATE TABLE outbox_events, inbox_events CASCADE");
    }

    @Test
    void scheduledWorkerDispatchesOutsideAnActiveTransaction() throws Exception {
        CountDownLatch dispatched = new CountDownLatch(1);
        AtomicBoolean transactionActive = new AtomicBoolean();
        doAnswer(invocation -> {
            transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            dispatched.countDown();
            return null;
        }).when(dispatcher).dispatch(any());

        UUID inboxId = UUID.randomUUID();
        UUID outboxId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO inbox_events (id, provider, event_id, payload) VALUES (?, ?, ?, ?::jsonb)",
                inboxId, "stripe", "evt_scheduler", "{\"id\":\"evt_scheduler\"}");
        outboxRepository.insert(outboxId, inboxId, "stripe", "evt_scheduler",
                "https://scheduler-target.test/webhook", "{\"id\":\"evt_scheduler\"}");

        assertThat(dispatched.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(transactionActive).isFalse();
        assertThat(awaitStatus(outboxId, "PUBLISHED", 10, TimeUnit.SECONDS)).isEqualTo("PUBLISHED");
    }

    private String awaitStatus(UUID outboxId, String expected, long timeout, TimeUnit unit)
            throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        String status;
        do {
            status = jdbcTemplate.queryForObject(
                    "SELECT status FROM outbox_events WHERE id = ?", String.class, outboxId);
            if (expected.equals(status)) {
                return status;
            }
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        return status;
    }
}
