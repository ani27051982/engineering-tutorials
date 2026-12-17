package com.tutorials.saga.core;

import java.util.random.RandomGenerator;

/**
 * Exponential back-off between attempts of one saga step, with optional jitter.
 *
 * <p>The delay before attempt {@code n + 1} is {@code min(cap, base x 2^(n-1))}. With jitter
 * ("equal jitter") half of it is fixed and the other half random, so it is never close to
 * zero yet sagas that failed together do not retry together. Without jitter, a thousand
 * sagas whose replies were lost in the same second all retry in the same millisecond, and
 * a participant that is just coming back from an outage meets a wall of retries (the
 * regression test {@code bugRetriesWithoutJitterArrivedInLockstep} measures exactly that).
 *
 * @param baseMicros first delay
 * @param capMicros  largest delay
 * @param jitter     randomise half of each delay
 * @author Animesh Kumar Dubey
 */
public record RetryPolicy(long baseMicros, long capMicros, boolean jitter) {

    /** 100 ms doubling up to 5 s, with jitter. */
    public static final RetryPolicy DEFAULT = new RetryPolicy(100_000, 5_000_000, true);

    /**
     * Validates the policy.
     *
     * @param baseMicros first delay, at least 1
     * @param capMicros  largest delay, at least the first
     * @param jitter     randomise half of each delay
     */
    public RetryPolicy {
        if (baseMicros < 1 || capMicros < baseMicros) {
            throw new IllegalArgumentException("need 1 <= base <= cap");
        }
    }

    /**
     * @param attempt the attempt that just failed, from 1
     * @param rng     random source (seeded in simulations)
     * @return the delay before the next attempt, in microseconds
     */
    public long backoff(int attempt, RandomGenerator rng) {
        int shift = Math.min(Math.max(attempt - 1, 0), 30);
        long d = Math.min(capMicros, baseMicros << shift);
        if (!jitter) {
            return d;
        }
        long half = d / 2;
        return half + rng.nextLong(d - half + 1);
    }

    /**
     * @param jitterOn whether to randomise
     * @return this policy with jitter switched on or off
     */
    public RetryPolicy withJitter(boolean jitterOn) {
        return new RetryPolicy(baseMicros, capMicros, jitterOn);
    }
}
