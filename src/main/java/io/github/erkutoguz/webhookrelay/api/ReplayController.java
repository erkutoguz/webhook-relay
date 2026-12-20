package io.github.erkutoguz.webhookrelay.api;

import io.github.erkutoguz.webhookrelay.outbox.OutboxEvent;
import io.github.erkutoguz.webhookrelay.outbox.OutboxRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/outbox")
public class ReplayController {

    private final OutboxRepository outboxRepository;

    public ReplayController(OutboxRepository outboxRepository) {
        this.outboxRepository = outboxRepository;
    }

    @GetMapping("/dead")
    public DeadEventsPage deadEvents(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) {
        if (page < 0 || size < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Page must be non-negative and size must be positive");
        }

        long totalElements = outboxRepository.countDeadEvents();
        long offset = (long) page * size;
        List<OutboxEvent> content = outboxRepository.findDeadEvents(size, offset);
        long totalPages = totalElements == 0 ? 0 : 1 + (totalElements - 1) / size;
        return new DeadEventsPage(content, page, size, totalElements, totalPages);
    }

    @PostMapping("/{id}/replay")
    public ResponseEntity<Void> replay(@PathVariable UUID id) {
        if (!outboxRepository.awakeDeadEvent(id)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.accepted().build();
    }

    public record DeadEventsPage(List<OutboxEvent> content, int page, int size,
                                 long totalElements, long totalPages) {
    }
}
