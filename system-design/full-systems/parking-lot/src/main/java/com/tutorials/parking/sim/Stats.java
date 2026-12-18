package com.tutorials.parking.sim;

import java.util.Arrays;

/**
 * Exact percentiles over every sample of a run (the simulations are small enough to keep them
 * all).
 *
 * @author Animesh Kumar Dubey
 */
public final class Stats {

    private long[] v = new long[256];
    private int n;

    /**
     * @param micros a latency in microseconds
     */
    public void add(long micros) {
        if (n == v.length) {
            v = Arrays.copyOf(v, n * 2);
        }
        v[n++] = micros;
    }

    /** @return samples */
    public int count() {
        return n;
    }

    /**
     * Nearest-rank percentile.
     *
     * @param q quantile in (0, 1]
     * @return milliseconds, one decimal
     */
    public double ms(double q) {
        if (n == 0) {
            return 0;
        }
        long[] s = Arrays.copyOf(v, n);
        Arrays.sort(s);
        int rank = (int) Math.ceil(q * n);
        return Math.round(s[Math.max(rank, 1) - 1] / 100.0) / 10.0;
    }

    /** @return mean in milliseconds, one decimal */
    public double meanMs() {
        if (n == 0) {
            return 0;
        }
        long sum = 0;
        for (int i = 0; i < n; i++) {
            sum += v[i];
        }
        return Math.round(sum / (double) n / 100.0) / 10.0;
    }
}
