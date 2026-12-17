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

    /**
     * Runnable demo of the Timeout lesson on a manual clock: a per-call time limiter lets a fast
     * downstream answer and cuts a slow one off at its timeout, and a request deadline shares one
     * budget across several calls so each call gets {@code min(remaining budget, its own timeout)};
     * once the budget is spent no call is made at all.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.timeout.TimeLimiter}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Timeout: TimeLimiter and Deadline ==");
        ManualClock clock = new ManualClock(0);
        TimeLimiter limiter = new TimeLimiter(clock);
        System.out.println("limiter.call(500, 200 ms service) -> "
                + limiter.call(500, new SimulatedDownstream<>(clock, 200, "price=1999")) + ", clock " + clock.getAsLong());
        try {
            limiter.call(500, new SimulatedDownstream<>(clock, 900, "stock=3"));
        } catch (CallTimeoutException e) {
            // The caller waited 500 ms, not 900: the limit protects the caller's own threads and latency.
            System.out.println("limiter.call(500, 900 ms service) -> error: " + e.getMessage() + " (HTTP "
                    + e.httpStatus() + "), clock " + clock.getAsLong());
        }

        clock.set(0);
        Deadline deadline = new Deadline(clock, 1000);
        System.out.println("new Deadline(budget 1000) -> remaining " + deadline.remainingMillis());
        System.out.println("call(price, 600 ms) -> " + deadline.call(new SimulatedDownstream<>(clock, 600, "price"))
                + ", remaining " + deadline.remainingMillis());
        try {
            deadline.call(new SimulatedDownstream<>(clock, 700, "stock"), 300);
        } catch (CallTimeoutException e) {
            System.out.println("call(stock, 700 ms, own timeout 300) -> error: " + e.getMessage() + ", remaining "
                    + deadline.remainingMillis());
        }
        SimulatedDownstream<String> reviews = new SimulatedDownstream<>(clock, 50, "reviews");
        System.out.println("call(reviews, 50 ms) -> " + deadline.call(reviews) + ", remaining " + deadline.remainingMillis());
        clock.advance(100);
        SimulatedDownstream<String> late = new SimulatedDownstream<>(clock, 10, "late");
        try {
            deadline.call(late);
        } catch (DeadlineExceededException e) {
            System.out.println("budget spent, call(late) -> error: " + e.getMessage() + " (downstream calls: "
                    + late.calls() + ")");
        }
    }
}
