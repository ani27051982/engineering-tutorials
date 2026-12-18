package com.tutorials.parking.core;

import java.util.SplittableRandom;

/**
 * A seeded random source with the distributions the simulations need. Same seed, same
 * numbers on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class Rand {

    private final SplittableRandom r;

    /**
     * @param seed seed
     */
    public Rand(long seed) {
        this.r = new SplittableRandom(seed);
    }

    /** @return uniform in [0, 1) */
    public synchronized double next() {
        return r.nextDouble();
    }

    /**
     * @param n bound
     * @return uniform in [0, n)
     */
    public synchronized int nextInt(int n) {
        return r.nextInt(n);
    }

    /**
     * @param p probability
     * @return true with probability p
     */
    public boolean chance(double p) {
        return next() < p;
    }

    /**
     * Exponential inter-arrival time.
     *
     * @param ratePerSecond events per second
     * @return seconds until the next event
     */
    public double exp(double ratePerSecond) {
        return -Math.log(1 - next()) / ratePerSecond;
    }

    /** @return a standard normal sample (Box-Muller) */
    public double gaussian() {
        double u1 = Math.max(1e-12, next());
        double u2 = next();
        return Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
    }

    /**
     * Log-normal sample: the usual shape of a network or service latency.
     *
     * @param median median
     * @param sigma  shape (0.4 is a tight service, 1.0 a long tail)
     * @return a positive sample
     */
    public double lognormal(double median, double sigma) {
        return median * Math.exp(sigma * gaussian());
    }

    /**
     * Uniform sample.
     *
     * @param lo low
     * @param hi high
     * @return uniform in [lo, hi)
     */
    public double uniform(double lo, double hi) {
        return lo + (hi - lo) * next();
    }

    /** @return an independent child stream */
    public synchronized Rand split() {
        return new Rand(r.nextLong());
    }
}
