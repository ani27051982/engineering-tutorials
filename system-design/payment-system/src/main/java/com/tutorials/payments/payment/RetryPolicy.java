package com.tutorials.payments.payment;

import java.time.Duration;

/**
 * How often and how patiently to call the provider (example 3).
 *
 * <p>Exponential back-off: wait {@code initial}, then {@code initial x multiplier}, ...,
 * never more than {@code max}. Production clients add random jitter so that thousands of
 * clients do not retry in lock-step; it is left out here to keep runs reproducible.
 *
 * @param maxAttempts  calls in total, at least 1
 * @param initial      wait after the first failure
 * @param multiplier   growth per attempt, at least 1
 * @param max          cap on one wait
 *
 * @author Animesh Kumar Dubey
 */
public record RetryPolicy(int maxAttempts, Duration initial, long multiplier, Duration max) {

    /** 3 attempts, waiting 200 ms then 400 ms. */
    public static final RetryPolicy DEFAULT = new RetryPolicy(3, Duration.ofMillis(200), 2, Duration.ofSeconds(2));

    /** Validates the fields. */
    public RetryPolicy {
        if (maxAttempts < 1 || multiplier < 1 || initial.isNegative() || max.compareTo(initial) < 0) {
            throw new IllegalArgumentException("invalid retry policy");
        }
    }

    /**
     * @param failedAttempt the attempt that just failed, from 1
     * @return how long to wait before the next one
     */
    public Duration backoff(int failedAttempt) {
        long ms = initial.toMillis();
        for (int i = 1; i < failedAttempt && ms < max.toMillis(); i++) {
            ms *= multiplier;
        }
        return Duration.ofMillis(Math.min(ms, max.toMillis()));
    }
}
