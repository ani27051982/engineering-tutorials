// Author: Animesh Kumar Dubey
package com.tutorials.pool.core;

import java.util.SplittableRandom;

/**
 * Delay before the next attempt to open a connection after a failure.
 *
 * <p>{@code fixed} retries after the same delay every time (the naive loop that turns a
 * database failover into a reconnect storm). {@code exponential} doubles from {@code base}
 * up to {@code cap}; with {@code jitter} it draws uniformly from [0, that delay] ("full
 * jitter"), so a thousand clients that failed at the same instant do not all come back at
 * the same instant.
 *
 * @param baseMicros first delay
 * @param capMicros  largest delay
 * @param doubling   true for exponential, false for a fixed delay of {@code baseMicros}
 * @param jitter     true to draw from [0, delay]
 * @author Animesh Kumar Dubey
 */
public record Backoff(long baseMicros, long capMicros, boolean doubling, boolean jitter) {

    /** @return a fixed 10 ms retry with no jitter: the naive reconnect loop */
    public static Backoff naive() {
        return new Backoff(10_000, 10_000, false, false);
    }

    /** @return exponential from 50 ms to 2 s with full jitter */
    public static Backoff standard() {
        return new Backoff(50_000, 2_000_000, true, true);
    }

    /**
     * @param attempt 1 for the first retry
     * @param rnd     random source (only used with jitter)
     * @return delay in microseconds
     */
    public long delay(int attempt, SplittableRandom rnd) {
        long d = baseMicros;
        if (doubling) {
            int shift = Math.min(Math.max(attempt - 1, 0), 30);
            d = Math.min(capMicros, baseMicros << shift);
        }
        if (jitter) {
            d = (long) (rnd.nextDouble() * d);
        }
        return Math.max(d, 0);
    }
}
