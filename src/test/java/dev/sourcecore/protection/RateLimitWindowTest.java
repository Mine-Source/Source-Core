package dev.sourcecore.protection;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RateLimitWindowTest {

    @Test
    void allowsConfiguredBurstThenRejectsExcess() {
        RateLimitWindow window = new RateLimitWindow();
        for (int i = 0; i < 40; i++) {
            assertTrue(window.tryAcquire(40, 1_000_000_000L));
        }
        assertFalse(window.tryAcquire(40, 1_000_000_000L));
    }

    @Test
    void refillsContinuouslyRatherThanResettingAtFixedWindowBoundary() {
        RateLimitWindow window = new RateLimitWindow();
        for (int i = 0; i < 10; i++) {
            assertTrue(window.tryAcquire(10, 900_000_000L));
        }
        assertFalse(window.tryAcquire(10, 999_999_999L));
        assertTrue(window.tryAcquire(10, 1_000_000_000L));
        assertFalse(window.tryAcquire(10, 1_000_000_000L));
    }

    @Test
    void refillsAtConfiguredRate() {
        RateLimitWindow window = new RateLimitWindow();
        for (int i = 0; i < 10; i++) {
            assertTrue(window.tryAcquire(10, 0L));
        }
        assertFalse(window.tryAcquire(10, 0L));
        for (int i = 0; i < 5; i++) {
            assertTrue(window.tryAcquire(10, 500_000_000L));
        }
        assertFalse(window.tryAcquire(10, 500_000_000L));
    }

    @Test
    void reducingLimitClampsExistingBurstCapacity() {
        RateLimitWindow window = new RateLimitWindow();
        for (int i = 0; i < 10; i++) {
            assertTrue(window.tryAcquire(10, 0L));
        }
        assertFalse(window.tryAcquire(3, 0L));
        assertFalse(window.tryAcquire(3, 0L));
        assertTrue(window.tryAcquire(3, 1_000_000_000L));
    }

    @Test
    void reportsOnlyOnceUntilARequestIsAllowedAgain() {
        RateLimitWindow window = new RateLimitWindow();
        assertTrue(window.tryAcquire(1, 0L));
        assertFalse(window.tryAcquire(1, 0L));
        assertTrue(window.markViolation());
        assertFalse(window.markViolation());
        assertTrue(window.tryAcquire(1, 1_000_000_000L));
        assertFalse(window.tryAcquire(1, 1_000_000_000L));
        assertTrue(window.markViolation());
    }
}
