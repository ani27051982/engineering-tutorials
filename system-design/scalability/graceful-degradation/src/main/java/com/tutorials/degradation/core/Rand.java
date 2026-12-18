package com.tutorials.degradation.core;

import java.util.SplittableRandom;

/**
 * Seeded randomness for latencies and workloads: one {@link SplittableRandom} per run,
 * consumed in event order, so every run with the same seed is identical.
 *
 * @author Animesh Kumar Dubey
 */
public final class Rand {

    private final SplittableRandom rng;

    /**
     * @param seed seed
     */
    public Rand(long seed) {
        this.rng = new SplittableRandom(seed);
    }

    /** @return uniform in [0, 1) */
    public synchronized double uniform() {
        return rng.nextDouble();
    }

    /**
     * @param p probability
     * @return true with probability p
     */
    public synchronized boolean chance(double p) {
        return p > 0 && rng.nextDouble() < p;
    }

    /**
     * Log-normal sample: median times e^(sigma * N(0,1)).
     *
     * @param median median
     * @param sigma  spread
     * @return a sample, at least 1
     */
    public synchronized long logNormal(long median, double sigma) {
        return Math.max(1, Math.round(median * Math.exp(sigma * rng.nextGaussian())));
    }

    /**
     * @param ratePerSecond Poisson rate
     * @return exponential gap in microseconds, at least 1
     */
    public synchronized long exponentialGapMicros(double ratePerSecond) {
        return Math.max(1, Math.round(-Math.log(1 - rng.nextDouble()) / ratePerSecond * 1e6));
    }

    /** Zipf sampler over ranks 1..n with exponent s, by inverse CDF. */
    public static final class Zipf {
        private final double[] cdf;

        /**
         * @param n ranks
         * @param s exponent (1.0: the top item gets about 1 / ln(n) of the traffic)
         */
        public Zipf(int n, double s) {
            cdf = new double[n];
            double sum = 0;
            for (int i = 0; i < n; i++) {
                sum += 1.0 / Math.pow(i + 1, s);
                cdf[i] = sum;
            }
            for (int i = 0; i < n; i++) {
                cdf[i] /= sum;
            }
        }

        /**
         * @param u uniform in [0, 1)
         * @return rank in 0..n-1 (0 is the most popular)
         */
        public int sample(double u) {
            int i = java.util.Arrays.binarySearch(cdf, u);
            return Math.min(cdf.length - 1, i >= 0 ? i : -i - 1);
        }

        /**
         * @param k top ranks
         * @return share of traffic that goes to the top k
         */
        public double shareOfTop(int k) {
            return k <= 0 ? 0 : cdf[Math.min(k, cdf.length) - 1];
        }
    }
}
