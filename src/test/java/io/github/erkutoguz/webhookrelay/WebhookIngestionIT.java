package io.github.erkutoguz.webhookrelay;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import io.github.erkutoguz.webhookrelay.config.RelayProperties;
import io.github.erkutoguz.webhookrelay.outbox.OutboxRepository;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(properties = {
        "relay.outbox.scheduler-enabled=false",
        "relay.providers.stripe.secret=it-test-secret",
        "relay.providers.stripe.targets[0]=https://stripe-target-1.test/webhook",
        "relay.providers.stripe.targets[1]=https://stripe-target-2.test/webhook",
        "relay.providers.github.secret=it-test-secret",
        "relay.providers.github.signature-algorithm=HMAC_SHA256",
        "relay.providers.github.signature-encoding=HEX",
        "relay.providers.github.signature-prefix=sha256="
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WebhookIngestionIT {

    private static final String SECRET = "it-test-secret";
    private static final String BODY = "{\"id\":\"evt_123\",\"amount\":42}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RelayProperties relayProperties;

    @MockitoSpyBean
    private OutboxRepository outboxRepository;

    @BeforeEach
    void clearInbox() {
        jdbcTemplate.execute("TRUNCATE TABLE inbox_events CASCADE");
    }

    @Test
    void acceptsPersistsFansOutWebhookAndIgnoresDuplicate() throws Exception {
        postWebhook("Stripe", "evt_123", BODY, signature(BODY))
                .andExpect(status().isAccepted())
                .andExpect(content().string(""));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_events", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT provider FROM inbox_events", String.class)).isEqualTo("stripe");
        assertThat(jdbcTemplate.queryForObject("SELECT payload ->> 'amount' FROM inbox_events", Integer.class)).isEqualTo(42);
        String inboxEventId = jdbcTemplate.queryForObject(
                "SELECT id::text FROM inbox_events WHERE provider = 'stripe' AND event_id = 'evt_123'", String.class);

        var outboxRows = jdbcTemplate.queryForList("""
                SELECT provider, inbox_event_id::text AS inbox_event_id, event_id, target_url,
                       payload ->> 'id' AS payload_id, payload ->> 'amount' AS payload_amount,
                       status, attempt_count
                FROM outbox_events
                ORDER BY target_url
                """);
        assertThat(outboxRows).hasSize(2).allSatisfy(row -> {
            assertThat(row.get("provider")).isEqualTo("stripe");
            assertThat(row.get("inbox_event_id")).isEqualTo(inboxEventId);
            assertThat(row.get("event_id")).isEqualTo("evt_123");
            assertThat(row.get("payload_id")).isEqualTo("evt_123");
            assertThat(row.get("payload_amount")).isEqualTo("42");
            assertThat(row.get("status")).isEqualTo("PENDING");
            assertThat(row.get("attempt_count")).isEqualTo(0);
        });
        assertThat(outboxRows).extracting(row -> row.get("target_url"))
                .containsExactly("https://stripe-target-1.test/webhook", "https://stripe-target-2.test/webhook");

        postWebhook("Stripe", "evt_123", BODY, signature(BODY))
                .andExpect(status().isAccepted())
                .andExpect(content().string(""));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_events", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events", Integer.class)).isEqualTo(2);
    }

    @Test
    void storesSameEventIdForDifferentProviders() throws Exception {
        postWebhook("stripe", "evt_shared", BODY, signature(BODY))
                .andExpect(status().isAccepted());
        postWebhook("github", "evt_shared", BODY, githubSignature(BODY))
                .andExpect(status().isAccepted());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_events", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForList("SELECT provider FROM inbox_events ORDER BY provider", String.class))
                .containsExactly("github", "stripe");
    }

    @Test
    void concurrentDuplicateIngestionCreatesOneInboxAndOneFanoutPerTarget() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = executor.submit(() -> postConcurrently(ready, start));
            Future<Integer> second = executor.submit(() -> postConcurrently(ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(202);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(202);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_events", Integer.class)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events", Integer.class)).isEqualTo(2);
            assertThat(jdbcTemplate.queryForList("SELECT target_url FROM outbox_events ORDER BY target_url", String.class))
                    .containsExactly("https://stripe-target-1.test/webhook", "https://stripe-target-2.test/webhook");
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void rollsBackInboxAndPartialFanoutWhenOutboxInsertFails() throws Exception {
        doAnswer(invocation -> {
            String targetUrl = invocation.getArgument(4);
            if (targetUrl.endsWith("target-2.test/webhook")) {
                throw new IllegalStateException("controlled fan-out failure");
            }
            return invocation.callRealMethod();
        }).when(outboxRepository).insert(any(), any(), anyString(), anyString(), anyString(), anyString());

        postWebhook("stripe", "evt_fanout_failure", BODY, signature(BODY))
                .andExpect(status().isInternalServerError());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inbox_events WHERE provider = 'stripe' AND event_id = 'evt_fanout_failure'", Integer.class))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE provider = 'stripe' AND event_id = 'evt_fanout_failure'", Integer.class))
                .isZero();
    }

    private int postConcurrently(CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Timed out waiting to start concurrent ingestion");
        }
        return postWebhook("stripe", "evt_concurrent_duplicate", BODY, signature(BODY))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void returnsNotFoundForUnknownProvider() throws Exception {
        mockMvc.perform(post("/api/v1/webhooks/unknown")
                        .header("X-Event-Id", "evt_unknown")
                        .header("X-Webhook-Signature", signature(BODY))
                        .contentType("application/json")
                        .content(BODY))
                .andExpect(status().isNotFound());
    }

    @Test
    void returnsUnauthorizedForWrongOrMissingSignature() throws Exception {
        postWebhook("stripe", "evt_bad_sig", BODY, "00")
                .andExpect(status().isUnauthorized());
        postWebhook("stripe", "evt_missing_sig", BODY, null)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void requiresConfiguredGithubSignaturePrefix() throws Exception {
        assertThat(relayProperties.providers().get("github").signaturePrefix()).isEqualTo("sha256=");
        postWebhook("github", "evt_github_prefixed", BODY, githubSignature(BODY))
                .andExpect(status().isAccepted());
        postWebhook("github", "evt_github_missing_prefix", BODY, signature(BODY))
                .andExpect(status().isUnauthorized());
        postWebhook("github", "evt_github_wrong_prefix", BODY, "sha512=" + signature(BODY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void verifiesExactUtf8RequestBodyBytes() throws Exception {
        String unicodeBody = "{\"id\":\"evt_utf8\",\"message\":\"café\"}";
        postWebhook("stripe", "evt_utf8", unicodeBody, signature(unicodeBody))
                .andExpect(status().isAccepted());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT payload ->> 'message' FROM inbox_events WHERE event_id = 'evt_utf8'", String.class))
                .isEqualTo("café");
    }

    @Test
    void returnsBadRequestForMissingOrBlankEventId() throws Exception {
        mockMvc.perform(post("/api/v1/webhooks/stripe")
                        .header("X-Webhook-Signature", signature(BODY))
                        .contentType("application/json")
                        .content(BODY))
                .andExpect(status().isBadRequest());
        postWebhook("stripe", " ", BODY, signature(BODY))
                .andExpect(status().isBadRequest());
    }

    @Test
    void returnsBadRequestForEmptyOrInvalidJsonBody() throws Exception {
        postWebhook("stripe", "evt_empty_body", "", signature(""))
                .andExpect(status().isBadRequest());
        postWebhook("stripe", "evt_invalid_body", "{invalid", signature("{invalid"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/webhooks/stripe")
                        .header("X-Event-Id", "evt_missing_body")
                        .header("X-Webhook-Signature", signature(""))
                        .contentType("application/json"))
                .andExpect(status().isBadRequest());
    }

    private org.springframework.test.web.servlet.ResultActions postWebhook(
            String provider, String eventId, String body, String signature) throws Exception {
        var request = post("/api/v1/webhooks/{provider}", provider)
                .contentType("application/json")
                .content(body);
        if (eventId != null) {
            request.header(provider.equalsIgnoreCase("github") ? "X-GitHub-Delivery" : "X-Event-Id", eventId);
        }
        if (signature != null) {
            request.header(provider.equalsIgnoreCase("github") ? "X-Hub-Signature-256" : "X-Webhook-Signature", signature);
        }
        return mockMvc.perform(request);
    }

    private static String signature(String body) {
        return signature(body, "");
    }

    private static String githubSignature(String body) {
        return signature(body, "sha256=");
    }

    private static String signature(String body, String prefix) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return prefix + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }
}
