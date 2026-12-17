package microservices.timeout;

import java.util.function.LongSupplier;

/**
 * Runs one downstream call with a timeout and enforces it afterwards: a downstream that answers
 * after its timeout broke its promise, and its late answer is discarded because the caller's own
 * budget has already moved on. Finishing exactly at the timeout is in time.
 *
 * @author Animesh Kumar Dubey
 */
public final class TimeLimiter {

    private final LongSupplier clock;

    /**
     * Creates a limiter.
     *
     * @param clock current time in milliseconds, used to measure calls
     */
    public TimeLimiter(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Calls the downstream with a timeout.
     *
     * @param timeoutMillis the most the call may take, at least 1
     * @param downstream the call
     * @param <T> result type
     * @return its answer
     * @throws IllegalArgumentException if {@code timeoutMillis < 1}
     * @throws CallTimeoutException if the call took longer than {@code timeoutMillis}
     */
    public <T> T call(long timeoutMillis, Downstream<T> downstream) {
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("timeoutMillis must be >= 1");
        }
        long started = clock.getAsLong();
        T value = downstream.call(timeoutMillis);
        long elapsed = clock.getAsLong() - started;
        if (elapsed > timeoutMillis) {
            throw new CallTimeoutException("answered after " + elapsed + " ms, timeout was " + timeoutMillis + " ms");
        }
        return value;
    }
}
