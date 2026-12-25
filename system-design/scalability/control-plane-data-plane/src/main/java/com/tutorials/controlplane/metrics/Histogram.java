package com.tutorials.controlplane.metrics;

import java.util.Arrays;

/**
 * Counts durations in buckets, for Prometheus.
 *
 * @author Animesh Kumar Dubey
 */
public final class Histogram {

    /** Upper bounds of the buckets in seconds. */
    static final double[] BOUNDS = {0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5};

    private final long[] buckets = new long[BOUNDS.length + 1];
    private double sum;

    /**
     * Adds a duration.
     *
     * @param seconds how long it took
     */
    public synchronized void add(double seconds) {
        int i = Arrays.binarySearch(BOUNDS, seconds);
        buckets[i >= 0 ? i : -i - 1]++;
        sum += seconds;
    }

    /** @return the sum of all durations in seconds */
    synchronized double sum() {
        return sum;
    }

    /** @return the count per bucket, each with all smaller ones in it; the last one is the count of all */
    synchronized long[] cumulative() {
        long[] out = buckets.clone();
        Arrays.parallelPrefix(out, Long::sum);
        return out;
    }
}
