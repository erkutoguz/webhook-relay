package io.github.erkutoguz.webhookrelay.outbox;

import java.time.Duration;

import io.github.erkutoguz.webhookrelay.config.RelayProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class HttpOutboxDispatcher implements OutboxDispatcher {

    private final RestClient restClient;

    public HttpOutboxDispatcher(RelayProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(properties.outbox().connectTimeoutMs()));
        requestFactory.setReadTimeout(Duration.ofMillis(properties.outbox().readTimeoutMs()));
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public void dispatch(OutboxEvent event) {
        restClient.post()
                .uri(event.targetUrl())
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Webhook-Provider", event.provider())
                .header("X-Webhook-Event-Id", event.eventId())
                .body(event.payload())
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                    throw new IllegalStateException(
                            "Webhook delivery failed with HTTP status " + response.getStatusCode());
                })
                .toBodilessEntity();
    }
}
