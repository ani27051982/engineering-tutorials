// Author: Animesh Kumar Dubey
package com.tutorials.tickets.metrics;

import java.util.Arrays;

/**
 * A latency histogram in microseconds that answers two questions.
 *
 * <ul>
 *   <li>Prometheus buckets: cumulative counts per upper bound, plus sum and count, so a
 *       dashboard can compute any quantile across many instances
 *       ({@code histogram_quantile(0.99, ...)});</li>
 *   <li>exact p50/p95/p99 over the most recent {@code window} samples (nearest rank), for
 *       the load test tables and for a quick look at one process.</li>
 * </ul>
 * Averages hide tails: a hold that waits behind a row lock, or a checkout whose payment
 * answer was lost and had to be asked again, barely moves the mean but dominates the p99.
 *
 * @author Animesh Kumar Dubey
 */
public final class LatencyHistogram {

    /** Bucket upper bounds in microseconds: 0.1 ms to 10 s. */
    static final long[] BOUNDS_MICROS = {
        100, 250, 500, 1_000, 2_500, 5_000, 10_000, 25_000, 50_000, 100_000, 250_000, 500_000,
        1_000_000, 2_500_000, 5_000_000, 10_000_000,
    };

    private final long[] buckets = new long[BOUNDS_MICROS.length + 1];
    private final long[] window;
    private long count;
    private long sumMicros;

    /** Creates a histogram that keeps the latest 65,536 samples for exact percentiles. */
    public LatencyHistogram() {
        this(1 << 16);
    }

    /**
     * Creates a histogram.
     *
     * @param window how many recent samples to keep for exact percentiles
     */
    public LatencyHistogram(int window) {
        if (window < 1) {
            throw new IllegalArgumentException("window must be >= 1");
        }
        this.window = new long[window];
    }

    /**
     * Records one observation.
     *
     * @param micros latency in microseconds, at least 0
     */
    public synchronized void record(long micros) {
        if (micros < 0) {
            throw new IllegalArgumentException("latency must be >= 0");
        }
        int i = Arrays.binarySearch(BOUNDS_MICROS, micros);
        buckets[i >= 0 ? i : -i - 1]++;
        window[(int) (count % window.length)] = micros;
        count++;
        sumMicros += micros;
    }

    /** @return observations recorded since creation */
    public synchronized long count() {
        return count;
    }

    /** @return sum of all observations in microseconds */
    public synchronized long sumMicros() {
        return sumMicros;
    }

    /**
     * Nearest-rank percentile over the recent window.
     *
     * @param q quantile between 0 (exclusive) and 1 (inclusive), for example 0.99
     * @return the latency in microseconds, or 0 when nothing was recorded
     */
    public synchronized long percentileMicros(double q) {
        if (q <= 0 || q > 1) {
            throw new IllegalArgumentException("q must be in (0, 1]");
        }
        int n = (int) Math.min(count, window.length);
        if (n == 0) {
            return 0;
        }
        long[] sorted = Arrays.copyOf(window, n);
        Arrays.sort(sorted);
        int rank = (int) Math.ceil(q * n);
        return sorted[Math.max(rank, 1) - 1];
    }

    /** @return cumulative counts per bucket, the last one being {@code +Inf} */
    public synchronized long[] cumulativeBuckets() {
        long[] out = new long[buckets.length];
        long running = 0;
        for (int i = 0; i < buckets.length; i++) {
            running += buckets[i];
            out[i] = running;
        }
        return out;
    }

    /** @return the bucket upper bounds in microseconds (the {@code +Inf} bucket is implied) */
    public static long[] boundsMicros() {
        return BOUNDS_MICROS.clone();
    }
}
