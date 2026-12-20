package io.github.erkutoguz.webhookrelay.api;

import java.time.Instant;

public record ApiErrorResponse(Instant timestamp, int status, String error, String message) {
}
