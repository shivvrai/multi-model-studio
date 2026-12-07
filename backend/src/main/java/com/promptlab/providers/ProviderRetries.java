package com.promptlab.providers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Bounded retry helper with exponential backoff and RFC 9110 Retry-After support for transient HTTP errors
 * (429 Too Many Requests, 502 Bad Gateway, 503 Service Unavailable).
 */
final class ProviderRetries {
    static final int DEFAULT_MAX_RETRIES = 2;
    static final long DEFAULT_BASE_DELAY_MS = 500L;
    static final long DEFAULT_MAX_RETRY_AFTER_MS = 10_000L;

    private ProviderRetries() {}

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    static boolean isRetryableStatus(int status) {
        return status == 429 || status == 502 || status == 503;
    }

    /**
     * Parses a {@code Retry-After} header value (non-negative seconds or RFC 1123 HTTP-date) into milliseconds
     * clamped to {@code [0, maxDelayMs]}. Returns empty if absent or invalid.
     */
    static Optional<Long> parseRetryAfterMillis(String header, long maxDelayMs, Clock clock) {
        if (header == null || header.isBlank()) return Optional.empty();
        String trimmed = header.trim();
        try {
            double seconds = Double.parseDouble(trimmed);
            if (!Double.isFinite(seconds) || seconds < 0) return Optional.empty();
            long ms = Math.round(seconds * 1000.0);
            return Optional.of(Math.min(ms, maxDelayMs));
        } catch (NumberFormatException ignored) {
            try {
                Instant target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                long ms = Math.max(0L, Duration.between(clock.instant(), target).toMillis());
                return Optional.of(Math.min(ms, maxDelayMs));
            } catch (DateTimeParseException ignoredDate) {
                return Optional.empty();
            }
        }
    }

    /**
     * Computes delay before retry {@code retryIndex} (0-based): honours a valid {@code Retry-After} header when
     * present, otherwise uses exponential backoff ({@code baseDelayMs * 2^retryIndex}) plus small jitter.
     */
    static long delayMillis(int retryIndex, String retryAfterHeader, long baseDelayMs, long maxRetryAfterMs, Clock clock) {
        Optional<Long> explicit = parseRetryAfterMillis(retryAfterHeader, maxRetryAfterMs, clock);
        if (explicit.isPresent()) return explicit.get();
        long backoff = baseDelayMs * (1L << Math.min(retryIndex, 10));
        long jitterBound = Math.max(1L, backoff / 2L);
        long jitter = ThreadLocalRandom.current().nextLong(jitterBound);
        return Math.min(backoff + jitter, maxRetryAfterMs);
    }

    static void pause(String provider, int retryIndex, String retryAfterHeader, long baseDelayMs, long maxRetryAfterMs,
                      Clock clock, Sleeper sleeper) {
        long ms = delayMillis(retryIndex, retryAfterHeader, baseDelayMs, maxRetryAfterMs, clock);
        if (ms <= 0L) return;
        try {
            sleeper.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException(ProviderException.Type.TIMEOUT, provider + " call was cancelled", null, e);
        }
    }
}
