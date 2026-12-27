package microservices.circuitbreaker;

import java.util.concurrent.atomic.AtomicLong;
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
 * lock so a slow call does not block other callers. While the HALF_OPEN trial runs, other callers
 * are rejected, so a recovering service gets one request. A call that started before the last
 * state change no longer counts when it finishes: a slow old success must not close an open breaker.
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
    private long period;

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
     * @param action the protected call; a thrown {@link RuntimeException} or {@link Error} counts as a
     *     failure
     * @param <T> result type
     * @return the action's result
     * @throws CircuitOpenException if the breaker is OPEN or a trial is running (the action did not run)
     * @throws RuntimeException the action's own exception, re-thrown after being recorded
     */
    public <T> T call(Supplier<T> action) {
        long callPeriod = beforeCall();
        T result;
        try {
            result = action.get();
        } catch (RuntimeException | Error e) { // an Error too: a trial must always end
            onFailure(callPeriod);
            throw e;
        }
        onSuccess(callPeriod);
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

    /** Lets a call through and returns the current period, or throws. */
    private synchronized long beforeCall() {
        if (state == CircuitState.HALF_OPEN) {
            throw new CircuitOpenException(0); // the trial is still running
        }
        if (state == CircuitState.OPEN) {
            long elapsed = clock.getAsLong() - openedAt;
            if (elapsed < resetTimeoutMillis) {
                throw new CircuitOpenException(resetTimeoutMillis - elapsed);
            }
            enter(CircuitState.HALF_OPEN); // this call is the trial
        }
        return period;
    }

    private synchronized void onSuccess(long callPeriod) {
        if (callPeriod != period) {
            return; // started before the breaker changed state: old news
        }
        consecutiveFailures = 0;
        if (state == CircuitState.HALF_OPEN) {
            enter(CircuitState.CLOSED);
        }
    }

    private synchronized void onFailure(long callPeriod) {
        if (callPeriod != period) {
            return;
        }
        if (state == CircuitState.CLOSED && ++consecutiveFailures < failureThreshold) {
            return;
        }
        // Threshold reached, or the trial failed: OPEN with a fresh timeout.
        enter(CircuitState.OPEN);
        openedAt = clock.getAsLong();
    }

    private void enter(CircuitState next) {
        state = next;
        period++; // outcomes of calls let through in an earlier period no longer count
    }

    /**
     * Runnable demo of the Circuit Breaker lesson on a fake clock: consecutive failures trip the
     * breaker OPEN, calls are then rejected without reaching the backend, after the reset timeout
     * one trial call is let through (HALF_OPEN), and its success closes the breaker again; a failed
     * trial re-opens it.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.circuitbreaker.CircuitBreaker}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Circuit Breaker ==");
        AtomicLong now = new AtomicLong();
        CircuitBreaker breaker = new CircuitBreaker(3, 5_000, now::get);
        int[] backendCalls = {0};
        boolean[] backendUp = {false};
        Supplier<String> backend = () -> {
            backendCalls[0]++;
            if (!backendUp[0]) {
                throw new IllegalStateException("503 from inventory");
            }
            return "stock=7";
        };
        System.out.println("new CircuitBreaker(threshold 3, reset 5000 ms) -> " + breaker.state());
        for (int i = 1; i <= 3; i++) {
            attempt(breaker, backend, "call " + i);
        }
        // OPEN: fail fast, the struggling backend gets no traffic at all.
        int before = backendCalls[0];
        now.set(1_000);
        attempt(breaker, backend, "t=1000 call");
        System.out.println("  backend calls while open: " + (backendCalls[0] - before));
        now.set(5_000);
        attempt(breaker, backend, "t=5000 trial (backend still down)");
        now.set(10_000);
        backendUp[0] = true;
        attempt(breaker, backend, "t=10000 trial (backend recovered)");
        attempt(breaker, backend, "next call");
    }

    private static void attempt(CircuitBreaker breaker, Supplier<String> backend, String label) {
        try {
            String result = breaker.call(backend);
            System.out.println(label + " -> " + result + ", state " + breaker.state());
        } catch (CircuitOpenException e) {
            System.out.println(label + " -> rejected: " + e.getMessage() + ", state " + breaker.state());
        } catch (IllegalStateException e) {
            System.out.println(label + " -> error: " + e.getMessage() + ", state " + breaker.state()
                    + ", failures " + breaker.consecutiveFailures());
        }
    }
}
