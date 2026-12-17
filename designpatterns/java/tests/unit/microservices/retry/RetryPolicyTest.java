package unit.microservices.retry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import microservices.retry.RetryConfig;
import microservices.retry.RetryExhaustedException;
import microservices.retry.RetryPolicy;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for RetryPolicy.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RetryPolicyTest {

    private final List<Long> delays = new ArrayList<>();
    private final RetryConfig config = new RetryConfig(4, 100, 2, 300);

    @Test
    void delaysGrowExponentiallyAndAreCapped() {
        assertEquals(List.of(100L, 200L, 300L, 300L),
                List.of(config.delayFor(0), config.delayFor(1), config.delayFor(2), config.delayFor(3)));
    }

    @Test
    void retriesUntilSuccess() {
        AtomicInteger calls = new AtomicInteger();
        String result = new RetryPolicy(config, delays::add).execute(() -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("transient");
            }
            return "done";
        });
        assertEquals("done", result);
        assertEquals(3, calls.get());
        assertEquals(List.of(100L, 200L), delays);
    }

    @Test
    void givesUpWithTheLastCause() {
        IllegalStateException last = new IllegalStateException("still down");
        RetryExhaustedException e = assertThrows(RetryExhaustedException.class,
                () -> new RetryPolicy(config, delays::add).execute(() -> {
                    throw last;
                }));
        assertEquals(4, e.attempts());
        assertSame(last, e.getCause());
        assertEquals(List.of(100L, 200L, 300L), delays); // no sleep after the final attempt
    }

    @Test
    void nonRetryableFailuresAreRethrownImmediately() {
        AtomicInteger calls = new AtomicInteger();
        RetryPolicy policy = new RetryPolicy(config, delays::add, d -> d,
                e -> !(e instanceof IllegalArgumentException));
        assertThrows(IllegalArgumentException.class, () -> policy.execute(() -> {
            calls.incrementAndGet();
            throw new IllegalArgumentException("bad request");
        }));
        assertEquals(1, calls.get());
        assertEquals(List.of(), delays);
    }

    @Test
    void jitterHookChangesTheSleptDelay() {
        RetryPolicy policy = new RetryPolicy(config, delays::add, d -> d / 2, e -> true);
        assertThrows(RetryExhaustedException.class, () -> policy.execute(() -> {
            throw new IllegalStateException();
        }));
        assertEquals(List.of(50L, 100L, 150L), delays);
    }

    @Test
    void invalidConfig() {
        assertThrows(IllegalArgumentException.class, () -> new RetryConfig(0, 100, 2, 300));
        assertThrows(IllegalArgumentException.class, () -> new RetryConfig(1, 100, 0, 300));
        assertThrows(IllegalArgumentException.class, () -> new RetryConfig(1, 500, 2, 300));
    }
}
