package microservices.timeout;

import java.util.function.LongSupplier;

/**
 * A request budget that starts when the object is created. Each downstream call gets only what is
 * left of it (optionally less), and once nothing is left no further calls are made: without this,
 * three calls with a 1000 ms timeout each could keep a 1000 ms request busy for three seconds.
 *
 * @author Animesh Kumar Dubey
 */
public final class Deadline {

    private final LongSupplier clock;
    private final TimeLimiter limiter;
    private final long expiresAt;

    /**
     * Starts a budget now.
     *
     * @param clock current time in milliseconds
     * @param budgetMillis the whole request's budget, not negative
     * @throws IllegalArgumentException for a negative budget
     */
    public Deadline(LongSupplier clock, long budgetMillis) {
        if (budgetMillis < 0) {
            throw new IllegalArgumentException("budgetMillis must be >= 0");
        }
        this.clock = clock;
        this.limiter = new TimeLimiter(clock);
        this.expiresAt = clock.getAsLong() + budgetMillis;
    }

    /**
     * Budget left.
     *
     * @return milliseconds left, never negative
     */
    public long remainingMillis() {
        return Math.max(0, expiresAt - clock.getAsLong());
    }

    /**
     * Whether the budget is spent.
     *
     * @return true when nothing is left
     */
    public boolean isExpired() {
        return remainingMillis() == 0;
    }

    /**
     * Calls the downstream with the remaining budget as its timeout.
     *
     * @param downstream the call
     * @param <T> result type
     * @return its answer
     * @throws DeadlineExceededException if no budget is left (the call is not made)
     * @throws CallTimeoutException if the call used up the remaining budget
     */
    public <T> T call(Downstream<T> downstream) {
        return call(downstream, Long.MAX_VALUE);
    }

    /**
     * Calls the downstream with {@code min(remaining budget, timeoutMillis)} as its timeout.
     *
     * @param downstream the call
     * @param timeoutMillis per-call cap, at least 1
     * @param <T> result type
     * @return its answer
     * @throws IllegalArgumentException if {@code timeoutMillis < 1}
     * @throws DeadlineExceededException if no budget is left (the call is not made)
     * @throws CallTimeoutException if the call used up its timeout
     */
    public <T> T call(Downstream<T> downstream, long timeoutMillis) {
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("timeoutMillis must be >= 1");
        }
        long remaining = remainingMillis();
        if (remaining == 0) {
            throw new DeadlineExceededException();
        }
        return limiter.call(Math.min(remaining, timeoutMillis), downstream);
    }
}
