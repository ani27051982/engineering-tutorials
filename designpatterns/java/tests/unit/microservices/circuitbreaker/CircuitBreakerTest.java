package unit.microservices.circuitbreaker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import microservices.circuitbreaker.CircuitBreaker;
import microservices.circuitbreaker.CircuitOpenException;
import microservices.circuitbreaker.CircuitState;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for CircuitBreaker.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CircuitBreakerTest {

    private final AtomicLong now = new AtomicLong();
    private final AtomicInteger backendCalls = new AtomicInteger();

    private final Supplier<String> ok = () -> {
        backendCalls.incrementAndGet();
        return "ok";
    };
    private final Supplier<String> boom = () -> {
        backendCalls.incrementAndGet();
        throw new IllegalStateException("boom");
    };

    @Test
    void passesResultsThroughWhileClosed() {
        CircuitBreaker cb = new CircuitBreaker(2, 100, now::get);
        assertEquals("ok", cb.call(ok));
        assertEquals(CircuitState.CLOSED, cb.state());
    }

    @Test
    void opensAfterThresholdAndRejectsWithoutCallingTheBackend() {
        CircuitBreaker cb = new CircuitBreaker(2, 100, now::get);
        assertThrows(IllegalStateException.class, () -> cb.call(boom));
        assertThrows(IllegalStateException.class, () -> cb.call(boom));
        assertEquals(CircuitState.OPEN, cb.state());
        int callsSoFar = backendCalls.get();
        assertThrows(CircuitOpenException.class, () -> cb.call(ok));
        assertEquals(callsSoFar, backendCalls.get());
    }

    @Test
    void halfOpenSuccessCloses() {
        CircuitBreaker cb = new CircuitBreaker(1, 100, now::get);
        assertThrows(IllegalStateException.class, () -> cb.call(boom));
        now.set(100);
        assertEquals("ok", cb.call(ok));
        assertEquals(CircuitState.CLOSED, cb.state());
        assertEquals(0, cb.consecutiveFailures());
    }

    @Test
    void halfOpenFailureReopensWithAFreshTimeout() {
        CircuitBreaker cb = new CircuitBreaker(1, 100, now::get);
        assertThrows(IllegalStateException.class, () -> cb.call(boom));
        now.set(150);
        assertThrows(IllegalStateException.class, () -> cb.call(boom));
        assertEquals(CircuitState.OPEN, cb.state());
        now.set(249); // 99 ms after re-opening: still open
        assertThrows(CircuitOpenException.class, () -> cb.call(ok));
        now.set(250);
        assertEquals("ok", cb.call(ok));
    }

    @Test
    void invalidSettings() {
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(0, 100, now::get));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(1, -1, now::get));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(1, 1, null));
    }
}
