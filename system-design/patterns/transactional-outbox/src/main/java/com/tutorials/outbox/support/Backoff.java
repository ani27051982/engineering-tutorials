package com.tutorials.outbox.support;

import java.util.Random;

/**
 * Exponential back-off with full jitter: wait a random time in
 * {@code [1, min(cap, base * 2^(attempt - 1))]} ms, with attempts counted from 1. The
 * jitter matters when a broker comes back after an outage: without it, every relay retries every partition at the same instant
 * and the first seconds after recovery look like a second outage (a retry storm).
 *
 * @param baseMs first ceiling in milliseconds
 * @param capMs  largest ceiling in milliseconds
 * @author Animesh Kumar Dubey
 */
public record Backoff(long baseMs, long capMs) {

    /** Validates the bounds. */
    public Backoff {
        if (baseMs < 1 || capMs < baseMs) {
            throw new IllegalArgumentException("need 1 <= baseMs <= capMs");
        }
    }

    /**
     * The ceiling before jitter.
     *
     * @param attempt failed attempts so far, from 1
     * @return the ceiling in milliseconds
     */
    public long ceilingMs(int attempt) {
        int shift = Math.min(Math.max(attempt - 1, 0), 30);
        return Math.min(capMs, baseMs << shift);
    }

    /**
     * A jittered delay.
     *
     * @param attempt failed attempts so far, from 1
     * @param random  the source of jitter (seeded in tests and the simulation)
     * @return the delay in milliseconds, at least 1
     */
    public long delayMs(int attempt, Random random) {
        long ceiling = ceilingMs(attempt);
        return 1 + (long) (random.nextDouble() * ceiling);
    }
}
