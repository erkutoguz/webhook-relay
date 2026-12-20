package io.github.erkutoguz.webhookrelay;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class WebhookRelayApplication {

    public static void main(String[] args) {
        SpringApplication.run(WebhookRelayApplication.class, args);
    }

}
