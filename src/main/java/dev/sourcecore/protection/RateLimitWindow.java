package dev.sourcecore.protection;

/**
 * Monotonic token bucket for one player/action pair.
 * Capacity equals the configured per-second limit; tokens refill continuously at that rate.
 */
final class RateLimitWindow {

    private double tokens;
    private long lastRefillNanos;
    private long lastTouchedNanos;
    private boolean initialized;
    private long lastViolationNanos;
    private boolean hasReportedViolation;

    boolean tryAcquire(int perSecond, long nowNanos) {
        if (perSecond <= 0) {
            return true;
        }
        if (!initialized) {
            tokens = perSecond;
            lastRefillNanos = nowNanos;
            initialized = true;
        } else {
            long elapsed = nowNanos - lastRefillNanos;
            if (elapsed > 0L) {
                tokens = Math.min(perSecond, tokens + elapsed * (perSecond / 1_000_000_000.0));
                lastRefillNanos = nowNanos;
            } else if (elapsed < 0L) {
                lastRefillNanos = nowNanos;
            }
            tokens = Math.min(tokens, perSecond);
        }
        lastTouchedNanos = nowNanos;
        if (tokens >= 1.0) {
            tokens -= 1.0;
            violationReported = false;
            return true;
        }
        return false;
    }

    boolean markViolation(long nowNanos) {
        if (hasReportedViolation && nowNanos - lastViolationNanos < 5_000_000_000L) {
            return false;
        }
        hasReportedViolation = true;
        lastViolationNanos = nowNanos;
        return true;
    }

    long lastTouchedNanos() {
        return lastTouchedNanos;
    }
}
