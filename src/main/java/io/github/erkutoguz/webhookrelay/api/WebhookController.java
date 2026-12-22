package io.github.erkutoguz.webhookrelay.api;

import io.github.erkutoguz.webhookrelay.inbox.WebhookIngestionService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;


@RestController
@RequestMapping("/api/v1/webhooks")
public class WebhookController {

    private final WebhookIngestionService ingestionService;

    public WebhookController(WebhookIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @PostMapping("/{provider}")
    public ResponseEntity<Void> receive(
            @PathVariable String provider,
            @RequestHeader HttpHeaders headers,
            @RequestBody(required = false) byte[] rawPayload
    ) {
        ingestionService.ingest(provider, headers, rawPayload);
        return ResponseEntity.accepted().build();
    }
}
