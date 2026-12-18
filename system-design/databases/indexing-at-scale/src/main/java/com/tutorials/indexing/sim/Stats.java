package com.tutorials.indexing.sim;

import com.tutorials.indexing.metrics.LatencyHistogram;

/**
 * Small helpers for the simulation's numbers.
 *
 * @author Animesh Kumar Dubey
 */
final class Stats {

    private Stats() {
    }

    /** Rounds to {@code places} decimals (half up), so golden files stay readable. */
    static double round(double v, int places) {
        return java.math.BigDecimal.valueOf(v).setScale(places, java.math.RoundingMode.HALF_UP).doubleValue();
    }

    /** A percentile of a histogram in milliseconds, 3 decimals. */
    static double ms(LatencyHistogram h, double q) {
        return round(h.percentileMicros(q) / 1000.0, 3);
    }

    /** A histogram with room for {@code n} samples. */
    static LatencyHistogram histogram(int n) {
        return new LatencyHistogram(Math.max(16, n));
    }

    /** An exponential sample with the given mean. */
    static double exp(java.util.SplittableRandom rng, double mean) {
        return -mean * Math.log(1 - rng.nextDouble());
    }
}
