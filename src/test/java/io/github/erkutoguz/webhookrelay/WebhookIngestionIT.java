package io.github.erkutoguz.webhookrelay;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "relay.providers.stripe.secret=it-test-secret",
        "relay.providers.github.secret=it-test-secret"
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

    @BeforeEach
    void clearInbox() {
        jdbcTemplate.execute("TRUNCATE TABLE inbox_events CASCADE");
    }

    @Test
    void acceptsAndPersistsWebhookAndIgnoresDuplicate() throws Exception {
        postWebhook("Stripe", "evt_123", BODY, signature(BODY))
                .andExpect(status().isAccepted())
                .andExpect(content().string(""));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_events", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT provider FROM inbox_events", String.class)).isEqualTo("stripe");
        assertThat(jdbcTemplate.queryForObject("SELECT payload ->> 'amount' FROM inbox_events", Integer.class)).isEqualTo(42);

        postWebhook("Stripe", "evt_123", BODY, signature(BODY))
                .andExpect(status().isAccepted())
                .andExpect(content().string(""));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_events", Integer.class)).isEqualTo(1);
    }

    @Test
    void storesSameEventIdForDifferentProviders() throws Exception {
        postWebhook("stripe", "evt_shared", BODY, signature(BODY))
                .andExpect(status().isAccepted());
        postWebhook("github", "evt_shared", BODY, signature(BODY))
                .andExpect(status().isAccepted());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_events", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForList("SELECT provider FROM inbox_events ORDER BY provider", String.class))
                .containsExactly("github", "stripe");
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
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }
}
