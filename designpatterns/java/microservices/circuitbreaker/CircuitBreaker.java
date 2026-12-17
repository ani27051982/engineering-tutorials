package microservices.circuitbreaker;

import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Stops calling a failing dependency for a while: the Circuit Breaker pattern.
 *
 * <p>State machine (identical to {@code circuitbreaker.json}):
 * <pre>
 * CLOSED    --failure #threshold--------------------&gt; OPEN      (opened_at = now)
 * CLOSED    --success-------------------------------&gt; CLOSED    (failure count = 0)
 * OPEN      --call before reset timeout-------------&gt; OPEN      (rejected, action not run)
 * OPEN      --call at/after reset timeout-----------&gt; HALF_OPEN (action runs as a trial)
 * HALF_OPEN --trial success-------------------------&gt; CLOSED
 * HALF_OPEN --trial failure-------------------------&gt; OPEN      (opened_at = now: a fresh timeout)
 * </pre>
 * Failures are <em>consecutive</em>: any success in CLOSED resets the count.
 *
 * <p>The OPEN to HALF_OPEN move happens lazily, on the next call; {@link #state()} keeps reporting
 * OPEN until then. Time comes from an injected clock so tests never sleep.
 *
 * <p>Thread safety: state changes are {@code synchronized}; the action itself runs outside the
 * lock so a slow call does not block other callers. In HALF_OPEN this simple version may let
 * several concurrent trials through; production libraries (Resilience4j) limit trial calls.
 *
 * @author Animesh Kumar Dubey
 */
public final class CircuitBreaker {

    private final int failureThreshold;
    private final long resetTimeoutMillis;
    private final LongSupplier clock;

    private CircuitState state = CircuitState.CLOSED;
    private int consecutiveFailures;
    private long openedAt;

    /**
     * Creates a breaker in state CLOSED.
     *
     * @param failureThreshold consecutive failures that trip the breaker, at least 1
     * @param resetTimeoutMillis how long to stay OPEN before a trial, not negative
     * @param clock current time in milliseconds
     * @throws IllegalArgumentException for invalid settings
     */
    public CircuitBreaker(int failureThreshold, long resetTimeoutMillis, LongSupplier clock) {
        if (failureThreshold < 1 || resetTimeoutMillis < 0 || clock == null) {
            throw new IllegalArgumentException("threshold >= 1, timeout >= 0 and a clock are required");
        }
        this.failureThreshold = failureThreshold;
        this.resetTimeoutMillis = resetTimeoutMillis;
        this.clock = clock;
    }

    /**
     * Runs the action through the breaker.
     *
     * @param action the protected call; a thrown {@link RuntimeException} counts as a failure
     * @param <T> result type
     * @return the action's result
     * @throws CircuitOpenException if the breaker is OPEN (the action did not run)
     * @throws RuntimeException the action's own exception, re-thrown after being recorded
     */
    public <T> T call(Supplier<T> action) {
        beforeCall();
        T result;
        try {
            result = action.get();
        } catch (RuntimeException e) {
            onFailure();
            throw e;
        }
        onSuccess();
        return result;
    }

    /**
     * The current state (OPEN is reported until the next call notices the timeout has passed).
     *
     * @return the state
     */
    public synchronized CircuitState state() {
        return state;
    }

    /**
     * Consecutive failures counted in CLOSED.
     *
     * @return failure count
     */
    public synchronized int consecutiveFailures() {
        return consecutiveFailures;
    }

    private synchronized void beforeCall() {
        if (state == CircuitState.OPEN) {
            long elapsed = clock.getAsLong() - openedAt;
            if (elapsed >= resetTimeoutMillis) {
                state = CircuitState.HALF_OPEN;
            } else {
                throw new CircuitOpenException(resetTimeoutMillis - elapsed);
            }
        }
    }

    private synchronized void onSuccess() {
        consecutiveFailures = 0;
        state = CircuitState.CLOSED;
    }

    private synchronized void onFailure() {
        if (state == CircuitState.HALF_OPEN) {
            trip();
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= failureThreshold) {
            trip();
        }
    }

    private void trip() {
        state = CircuitState.OPEN;
        openedAt = clock.getAsLong();
    }
}
