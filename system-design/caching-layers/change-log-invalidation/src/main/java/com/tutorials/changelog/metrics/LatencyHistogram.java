package com.tutorials.changelog.metrics;

import java.util.Arrays;

/**
 * Durations in microseconds: cumulative buckets for Prometheus, and exact percentiles over the
 * most recent samples for tables and quick looks.
 *
 * @author Animesh Kumar Dubey
 */
public final class LatencyHistogram {

    /** Upper bounds of the buckets in microseconds, 0.25 ms to 10 s. */
    static final long[] BOUNDS = {250, 500, 1_000, 2_500, 5_000, 10_000, 25_000, 50_000, 100_000, 250_000, 1_000_000,
        10_000_000};

    private final long[] buckets = new long[BOUNDS.length + 1];
    private final long[] recent;
    private long count;
    private long sum;
    private long max;

    /**
     * Creates a histogram.
     *
     * @param window recent samples kept for percentiles
     */
    public LatencyHistogram(int window) {
        this.recent = new long[window];
    }

    /**
     * Adds a sample.
     *
     * @param micros duration
     */
    public synchronized void record(long micros) {
        int i = Arrays.binarySearch(BOUNDS, micros);
        buckets[i >= 0 ? i : -i - 1]++;
        recent[(int) (count % recent.length)] = micros;
        count++;
        sum += micros;
        max = Math.max(max, micros);
    }

    /** @return samples so far */
    public synchronized long count() {
        return count;
    }

    /** @return sum of all samples */
    public synchronized long sum() {
        return sum;
    }

    /** @return the largest sample */
    public synchronized long max() {
        return max;
    }

    /** @return the mean, 0 without samples */
    public synchronized double mean() {
        return count == 0 ? 0 : (double) sum / count;
    }

    /**
     * Nearest-rank percentile over the recent samples.
     *
     * @param q between 0 and 1, for example 0.99
     * @return microseconds, 0 without samples
     */
    public synchronized long percentile(double q) {
        int n = (int) Math.min(count, recent.length);
        if (n == 0) {
            return 0;
        }
        long[] sorted = Arrays.copyOf(recent, n);
        Arrays.sort(sorted);
        return sorted[Math.max(0, (int) Math.ceil(q * n) - 1)];
    }

    /** @return counts per bucket, each including the smaller ones; the last is everything */
    synchronized long[] cumulative() {
        long[] out = buckets.clone();
        Arrays.parallelPrefix(out, Long::sum);
        return out;
    }
}
