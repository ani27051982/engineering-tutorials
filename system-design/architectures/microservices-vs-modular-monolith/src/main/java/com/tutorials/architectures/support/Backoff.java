package com.tutorials.architectures.support;

import java.util.Random;

/**
 * Exponential back-off with full jitter: wait a random time in
 * {@code [1, min(cap, base * 2^(attempt-1))]}, in whatever unit the
 * caller uses (milliseconds for real RPCs, microseconds in the simulation). The jitter
 * matters when a service comes back after an outage: without it, every caller retries at
 * the same instant, and the first seconds after recovery look like a second outage (a
 * retry storm).
 *
 * @param base first ceiling
 * @param cap  largest ceiling
 * @author Animesh Kumar Dubey
 */
public record Backoff(long base, long cap) {

    /** Validates the bounds. */
    public Backoff {
        if (base < 1 || cap < base) {
            throw new IllegalArgumentException("need 1 <= base <= cap");
        }
    }

    /**
     * The ceiling before jitter.
     *
     * @param attempt failed attempts so far, from 1
     * @return the ceiling
     */
    public long ceiling(int attempt) {
        int shift = Math.min(Math.max(attempt - 1, 0), 30);
        return Math.min(cap, base << shift);
    }

    /**
     * A jittered delay.
     *
     * @param attempt failed attempts so far, from 1
     * @param random  the source of jitter (seeded in tests and the simulation)
     * @return the delay, at least 1
     */
    public long delay(int attempt, Random random) {
        long ceiling = ceiling(attempt);
        return 1 + (long) (random.nextDouble() * ceiling);
    }
}
