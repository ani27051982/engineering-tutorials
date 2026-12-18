package com.tutorials.indexing.support;

import java.util.SplittableRandom;

/**
 * Exponential back-off with "equal jitter": attempt {@code n} waits between half and all of
 * {@code min(cap, base * 2^n)}. The jitter spreads retries of many senders (here: the async
 * global-index updaters after an index shard comes back) so they do not arrive as one storm.
 *
 * @param baseMicros first delay
 * @param capMicros  largest delay
 * @author Animesh Kumar Dubey
 */
public record Backoff(long baseMicros, long capMicros) {

    /**
     * Delay before a retry.
     *
     * @param attempt 0 for the first retry
     * @param rng     source of jitter (seeded in tests and simulations)
     * @return microseconds to wait
     */
    public long delayMicros(int attempt, SplittableRandom rng) {
        long ceiling = Math.min(capMicros, baseMicros << Math.min(attempt, 30));
        long half = ceiling / 2;
        return half + (half == 0 ? 0 : rng.nextLong(half + 1));
    }
}
