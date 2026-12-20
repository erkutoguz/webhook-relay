package io.github.erkutoguz.webhookrelay;

import org.springframework.boot.SpringApplication;

public class TestWebhookRelayApplication {

    public static void main(String[] args) {
        SpringApplication.from(WebhookRelayApplication::main).with(TestcontainersConfiguration.class).run(args);
    }

}
