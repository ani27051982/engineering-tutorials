// Author: Animesh Kumar Dubey
package com.tutorials.pool.sim;

import com.tutorials.pool.core.Scheduler;
import java.util.SplittableRandom;
import java.util.function.LongToDoubleFunction;

/**
 * Workload generators on the virtual clock.
 *
 * @author Animesh Kumar Dubey
 */
public final class Arrivals {

    private Arrivals() {
    }

    /**
     * Open load: Poisson arrivals whose rate may change over time (a burst). Requests keep
     * arriving whatever happens to earlier ones, as real users do.
     *
     * @param s       the clock
     * @param rnd     random source
     * @param from    first possible arrival, microseconds
     * @param to      no arrivals at or after this time
     * @param rate    arrivals per second at a given time
     * @param arrival called for every arrival with its sequence number
     */
    public static void poisson(Scheduler s, SplittableRandom rnd, long from, long to, LongToDoubleFunction rate,
                               java.util.function.LongConsumer arrival) {
        long[] seq = new long[1];
        Runnable[] next = new Runnable[1];
        next[0] = () -> {
            arrival.accept(seq[0]++);
            schedule(s, rnd, to, rate, next[0]);
        };
        s.at(from, () -> schedule(s, rnd, to, rate, next[0]));
    }

    private static void schedule(Scheduler s, SplittableRandom rnd, long to, LongToDoubleFunction rate, Runnable next) {
        double r = rate.applyAsDouble(s.now());
        if (r <= 0) {
            return;
        }
        long gap = Math.max(1, Math.round(-Math.log(1 - rnd.nextDouble()) / r * 1e6));
        if (s.now() + gap < to) {
            s.schedule(gap, next);
        }
    }

    /**
     * A rate that is {@code base} except {@code burst} between {@code burstFrom} and
     * {@code burstTo}.
     *
     * @param base      requests per second
     * @param burst     requests per second during the burst
     * @param burstFrom start of the burst, microseconds
     * @param burstTo   end of the burst, microseconds
     * @return the rate function
     */
    public static LongToDoubleFunction burst(double base, double burst, long burstFrom, long burstTo) {
        return t -> t >= burstFrom && t < burstTo ? burst : base;
    }
}
