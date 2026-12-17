package com.tutorials.writepolicies.db;

import java.util.Random;

/**
 * How slow the database is. Each call costs its base time times a jitter in
 * {@code [0.75, 1.25)}, and with probability {@code tailProbability} it is
 * {@code tailMultiplier} times slower (a slow query, a lock wait, a garbage-collection pause
 * in the caller, a retransmit). The tail is what opens the race windows of cache-aside: a
 * reader whose response is 40 ms late writes an old value into the cache after a writer
 * has already invalidated it.
 *
 * @param readMicros         a point read
 * @param writeMicros        a single-row write (commit included)
 * @param batchBaseMicros    a multi-row write: fixed part (round trip, commit)
 * @param batchPerRowMicros  a multi-row write: per row
 * @param tailProbability    chance that a call lands in the slow tail
 * @param tailMultiplier     how much slower a tail call is
 * @param timeoutMicros      how long a caller waits for a database that is down
 * @author Animesh Kumar Dubey
 */
public record LatencyModel(long readMicros, long writeMicros, long batchBaseMicros, long batchPerRowMicros,
                           double tailProbability, double tailMultiplier, long timeoutMicros) {

    /** Validates the numbers. */
    public LatencyModel {
        if (readMicros < 0 || writeMicros < 0 || batchBaseMicros < 0 || batchPerRowMicros < 0 || timeoutMicros < 0) {
            throw new IllegalArgumentException("latencies must be >= 0");
        }
        if (tailProbability < 0 || tailProbability > 1 || tailMultiplier < 1) {
            throw new IllegalArgumentException("need 0 <= tailProbability <= 1 and tailMultiplier >= 1");
        }
    }

    /** @return a primary database in the same region: 2 ms reads, 4 ms writes, 2% of calls 10x slower */
    public static LatencyModel standard() {
        return new LatencyModel(2_000, 4_000, 4_000, 100, 0.02, 10, 50_000);
    }

    /** @return fixed costs with no jitter and no tail, for examples that need exact numbers */
    public static LatencyModel fixed() {
        return new LatencyModel(2_000, 4_000, 4_000, 100, 0, 1, 50_000);
    }

    /** @return a database with no latency at all (unit tests of logic) */
    public static LatencyModel instant() {
        return new LatencyModel(0, 0, 0, 0, 0, 1, 0);
    }

    /**
     * Samples one call's cost.
     *
     * @param base   the call's base cost
     * @param random the database's seeded random source
     * @return microseconds
     */
    long sample(long base, Random random) {
        if (base == 0) {
            return 0;
        }
        double jitter = tailProbability == 0 && tailMultiplier == 1 ? 1 : 0.75 + 0.5 * random.nextDouble();
        double tail = tailProbability > 0 && random.nextDouble() < tailProbability ? tailMultiplier : 1;
        return Math.max(1, Math.round(base * jitter * tail));
    }
}
