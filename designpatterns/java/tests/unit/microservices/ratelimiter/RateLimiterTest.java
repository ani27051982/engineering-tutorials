package unit.microservices.ratelimiter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicLong;
import microservices.ratelimiter.RateLimitDecision;
import microservices.ratelimiter.RateLimiter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for RateLimiter.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RateLimiterTest {

    private final AtomicLong clock = new AtomicLong();

    @Test
    void burstUpToCapacityThenRetryAfter() {
        RateLimiter limiter = new RateLimiter(2, 1, clock::get);
        assertEquals(new RateLimitDecision(true, 0, 1), limiter.tryAcquire("k"));
        assertEquals(new RateLimitDecision(true, 0, 0), limiter.tryAcquire("k"));
        assertEquals(new RateLimitDecision(false, 1000, 0), limiter.tryAcquire("k"));
        clock.set(400);
        assertEquals(600, limiter.tryAcquire("k").retryAfterMillis());
    }

    @Test
    void waitingExactlyRetryAfterSucceeds() {
        RateLimiter limiter = new RateLimiter(1, 3, clock::get);
        limiter.tryAcquire("k");
        long wait = limiter.tryAcquire("k").retryAfterMillis();
        assertEquals(334, wait);
        clock.addAndGet(wait);
        assertTrue(limiter.tryAcquire("k").allowed());
    }

    @Test
    void keysDoNotShareABucket() {
        RateLimiter limiter = new RateLimiter(1, 1, clock::get);
        assertTrue(limiter.tryAcquire("a").allowed());
        assertFalse(limiter.tryAcquire("a").allowed());
        assertTrue(limiter.tryAcquire("b").allowed());
    }

    @Test
    void refillNeverExceedsCapacityEvenAfterAVeryLongIdle() {
        RateLimiter limiter = new RateLimiter(2, 1_000_000, clock::get);
        limiter.tryAcquire("k");
        clock.set(Long.MAX_VALUE / 2);
        assertEquals(1, limiter.tryAcquire("k").remaining());
    }

    @Test
    void overridesApplyToOneKeyAndOnlyClamp() {
        RateLimiter limiter = new RateLimiter(5, 1, clock::get);
        limiter.setOverride("partner", 10, 10);
        assertArrayEquals(new long[] {10, 10}, limiter.limitsFor("partner"));
        assertArrayEquals(new long[] {5, 1}, limiter.limitsFor("other"));
        assertEquals(9, limiter.tryAcquire("partner").remaining());
        limiter.tryAcquire("k");
        limiter.setOverride("k", 2, 1);
        assertEquals(1, limiter.tryAcquire("k").remaining());
        limiter.setOverride("k", 50, 1);
        assertEquals(0, limiter.tryAcquire("k").remaining());
    }

    @Test
    void invalidArgumentsFail() {
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(0, 1, clock::get));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(1, 0, clock::get));
        RateLimiter limiter = new RateLimiter(1, 1, clock::get);
        assertThrows(IllegalArgumentException.class, () -> limiter.setOverride("k", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> limiter.setOverride("", 1, 1));
        assertThrows(IllegalArgumentException.class, () -> limiter.tryAcquire(""));
    }
}
