package microservices.retry;

import java.util.ArrayList;
import java.util.List;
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

    /**
     * Runnable demo of the Retry lesson with a recording sleeper (nothing really sleeps): a flaky
     * call succeeds on the third attempt after capped exponential backoff, a call that keeps
     * failing gives up with {@link RetryExhaustedException}, a non-retryable failure is re-thrown
     * at once, and an invalid configuration is rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.retry.RetryPolicy}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Retry: RetryPolicy ==");
        RetryConfig config = new RetryConfig(4, 100, 2, 250);
        System.out.println("RetryConfig(4 attempts, base 100, x2, max 250) -> delays " + config.delayFor(0) + ", "
                + config.delayFor(1) + ", " + config.delayFor(2) + " (capped)");
        // The sleeper is injected, so the demo records the waits instead of blocking.
        List<Long> waits = new ArrayList<>();
        RetryPolicy retry = new RetryPolicy(config, waits::add);
        int[] calls = {0};
        String body = retry.execute(() -> {
            calls[0]++;
            if (calls[0] < 3) {
                throw new IllegalStateException("timeout #" + calls[0]);
            }
            return "200 OK";
        });
        System.out.println("flaky call -> " + body + " after " + calls[0] + " attempts, slept " + waits);

        waits.clear();
        try {
            retry.execute(() -> {
                throw new IllegalStateException("connection refused");
            });
        } catch (RetryExhaustedException e) {
            System.out.println("always failing -> error: " + e.getMessage() + " (attempts " + e.attempts()
                    + ", slept " + waits + ")");
        }
        // Only transient failures are worth retrying; a bad request will fail the same way again.
        RetryPolicy selective = new RetryPolicy(config, waits::add, d -> d, e -> e instanceof IllegalStateException);
        waits.clear();
        try {
            selective.execute(() -> {
                throw new IllegalArgumentException("400 bad request");
            });
        } catch (IllegalArgumentException e) {
            System.out.println("non-retryable failure -> error: " + e.getMessage() + " (slept " + waits + ")");
        }
        try {
            new RetryConfig(0, 100, 2, 250);
        } catch (IllegalArgumentException e) {
            System.out.println("RetryConfig(0 attempts) -> error: " + e.getMessage());
        }
    }
}
