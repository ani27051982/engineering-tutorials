package microservices.retry;

import java.util.function.LongUnaryOperator;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Re-runs a failing call with exponential backoff: the Retry pattern.
 *
 * <p>Only retry operations that are safe to repeat (idempotent reads, PUTs, requests carrying an
 * idempotency key). Retrying a non-idempotent "charge card" call can charge twice.
 *
 * <p>Jitter: when many clients fail at the same moment, identical backoff makes them all retry at
 * the same moment too (a "thundering herd"). A jitter function randomises each delay; it defaults
 * to none so the behaviour stays deterministic and matches {@code retry.json}.
 *
 * <p>Some failures should not be retried at all (a 400 Bad Request, or an open circuit breaker);
 * the {@code retryOn} predicate decides, and a non-retryable failure is re-thrown at once.
 *
 * @author Animesh Kumar Dubey
 */
public final class RetryPolicy {

    private final RetryConfig config;
    private final Sleeper sleeper;
    private final LongUnaryOperator jitter;
    private final Predicate<RuntimeException> retryOn;

    /**
     * Retries every {@link RuntimeException}, no jitter.
     *
     * @param config backoff settings
     * @param sleeper how to wait
     */
    public RetryPolicy(RetryConfig config, Sleeper sleeper) {
        this(config, sleeper, LongUnaryOperator.identity(), e -> true);
    }

    /**
     * Full control.
     *
     * @param config backoff settings
     * @param sleeper how to wait
     * @param jitter maps the computed delay to the delay actually slept
     * @param retryOn true for failures worth retrying
     */
    public RetryPolicy(RetryConfig config, Sleeper sleeper, LongUnaryOperator jitter,
                       Predicate<RuntimeException> retryOn) {
        this.config = config;
        this.sleeper = sleeper;
        this.jitter = jitter;
        this.retryOn = retryOn;
    }

    /**
     * Runs the action, retrying on failure.
     *
     * @param action the call to make; a thrown {@link RuntimeException} is a failure
     * @param <T> result type
     * @return the first successful result
     * @throws RetryExhaustedException if all {@code maxAttempts} attempts failed
     * @throws RuntimeException a non-retryable failure, re-thrown unchanged
     */
    public <T> T execute(Supplier<T> action) {
        for (int attempt = 1; ; attempt++) {
            try {
                return action.get();
            } catch (RuntimeException e) {
                if (!retryOn.test(e)) {
                    throw e;
                }
                if (attempt >= config.maxAttempts()) {
                    throw new RetryExhaustedException(attempt, e);
                }
                // No sleep after the final attempt: there is nothing left to wait for.
                sleeper.sleep(jitter.applyAsLong(config.delayFor(attempt - 1)));
            }
        }
    }
}
