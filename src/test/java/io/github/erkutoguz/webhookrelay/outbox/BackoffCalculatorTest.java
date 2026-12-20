package io.github.erkutoguz.webhookrelay.outbox;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackoffCalculatorTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void delayGrowsExponentiallyWithAttemptCount() {
        assertEquals(NOW.plusSeconds(10), retryAt(1, 100, 0.5));
        assertEquals(NOW.plusSeconds(20), retryAt(2, 100, 0.5));
        assertEquals(NOW.plusSeconds(40), retryAt(3, 100, 0.5));
    }

    @Test
    void delayDoesNotExceedMaximum() {
        assertEquals(NOW.plusSeconds(50), retryAt(4, 50, 1.0));
    }

    @Test
    void jitterStaysWithinTwentyPercentOfBaseDelay() {
        Instant minimum = retryAt(1, 100, 0.0);
        Instant maximum = retryAt(1, 100, 1.0);

        assertEquals(NOW.plusSeconds(8), minimum);
        assertEquals(NOW.plusSeconds(12), maximum);
        assertTrue(minimum.isBefore(maximum));
    }

    private static Instant retryAt(int attemptCount, long maxBackoffSeconds, double jitter) {
        return BackoffCalculator.nextRetryAt(NOW, attemptCount, 10, maxBackoffSeconds, () -> jitter);
    }
}
