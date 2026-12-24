package com.tutorials.changelog.support;

import java.util.Random;

/**
 * The modelled round trips. A database call takes its base time plus or minus the spread, and a
 * small share of calls takes {@code tailTimes} longer. The slow tail matters here: a slow read
 * is what lets an old value arrive at the cache after its delete.
 *
 * @param cacheMicros one cache round trip
 * @param readMicros  base time of a database read
 * @param writeMicros base time of a database write
 * @param spread      plus or minus this share of the base time
 * @param tailShare   share of database calls that are slow
 * @param tailTimes   how many times slower they are
 * @author Animesh Kumar Dubey
 */
public record Latency(long cacheMicros, long readMicros, long writeMicros, double spread, double tailShare,
                      double tailTimes) {

    /** @return cache 0.25 ms, read 2 ms, write 4 ms, plus or minus 25%, 2% of calls 10 times slower */
    public static Latency standard() {
        return new Latency(250, 2_000, 4_000, 0.25, 0.02, 10);
    }

    /** @return the same base times with no spread and no tail */
    public static Latency fixed() {
        return new Latency(250, 2_000, 4_000, 0, 0, 1);
    }

    /** @return no waiting at all */
    public static Latency none() {
        return new Latency(0, 0, 0, 0, 0, 1);
    }

    /**
     * Draws the time of one database call.
     *
     * @param base   {@link #readMicros()} or {@link #writeMicros()}
     * @param random seeded source of randomness
     * @return microseconds
     */
    public long sample(long base, Random random) {
        double t = base * (1 + spread * (2 * random.nextDouble() - 1));
        return Math.round(random.nextDouble() < tailShare ? t * tailTimes : t);
    }
}
