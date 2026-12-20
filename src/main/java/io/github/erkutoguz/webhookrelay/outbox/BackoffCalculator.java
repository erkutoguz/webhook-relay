package io.github.erkutoguz.webhookrelay.outbox;

import java.time.Instant;
import java.util.Objects;
import java.util.function.DoubleSupplier;

public final class BackoffCalculator {

    private static final double JITTER_FACTOR = 0.2;

    private BackoffCalculator() {
    }

    public static Instant nextRetryAt(Instant now, int attemptCount, long baseBackoffSeconds,
                                      long maxBackoffSeconds, DoubleSupplier jitterSource) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(jitterSource, "jitterSource");
        if (attemptCount < 1) {
            throw new IllegalArgumentException("attemptCount must be at least 1");
        }
        if (baseBackoffSeconds < 0 || maxBackoffSeconds < 0) {
            throw new IllegalArgumentException("Backoff seconds must not be negative");
        }

        double jitter = jitterSource.getAsDouble();
        if (!Double.isFinite(jitter) || jitter < 0.0 || jitter > 1.0) {
            throw new IllegalArgumentException("jitter must be between 0.0 and 1.0");
        }

        double exponentialBackoff = baseBackoffSeconds * Math.pow(2.0, attemptCount - 1);
        double jitteredBackoff = exponentialBackoff * (1.0 - JITTER_FACTOR + 2.0 * JITTER_FACTOR * jitter);
        long delaySeconds = Math.min(maxBackoffSeconds, Math.round(jitteredBackoff));
        return now.plusSeconds(delaySeconds);
    }
}
