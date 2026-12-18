// Author: Animesh Kumar Dubey
package com.tutorials.pool.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;

/**
 * Small helpers for the scenarios: exact nearest-rank percentiles over all samples (the
 * histogram keeps a window; scenarios want every sample) and rounding for golden files.
 *
 * @author Animesh Kumar Dubey
 */
public final class Stats {

    private Stats() {
    }

    /**
     * @param micros samples in microseconds (not modified)
     * @param n      how many of them are used
     * @param q      quantile in (0, 1]
     * @return the nearest-rank percentile in milliseconds, 0 when empty
     */
    public static double percentileMs(long[] micros, int n, double q) {
        if (n == 0) {
            return 0;
        }
        long[] s = Arrays.copyOf(micros, n);
        Arrays.sort(s);
        int rank = (int) Math.ceil(q * n);
        return round(s[Math.max(rank, 1) - 1] / 1000.0, 2);
    }

    /**
     * @param v      a value
     * @param places decimal places
     * @return v rounded half-up, so goldens are stable text
     */
    public static double round(double v, int places) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return 0;
        }
        return BigDecimal.valueOf(v).setScale(places, RoundingMode.HALF_UP).doubleValue();
    }

    /** A growable array of microsecond samples. */
    public static final class Samples {
        private long[] data = new long[1024];
        private int n;

        /**
         * @param micros one sample
         */
        public void add(long micros) {
            if (n == data.length) {
                data = Arrays.copyOf(data, n * 2);
            }
            data[n++] = micros;
        }

        /** @return samples added */
        public int count() {
            return n;
        }

        /**
         * @param q quantile in (0, 1]
         * @return percentile in milliseconds
         */
        public double ms(double q) {
            return percentileMs(data, n, q);
        }

        /** @return the largest sample in milliseconds */
        public double maxMs() {
            long m = 0;
            for (int i = 0; i < n; i++) {
                m = Math.max(m, data[i]);
            }
            return round(m / 1000.0, 2);
        }

        /** @return the mean in milliseconds */
        public double meanMs() {
            if (n == 0) {
                return 0;
            }
            double s = 0;
            for (int i = 0; i < n; i++) {
                s += data[i];
            }
            return round(s / n / 1000.0, 2);
        }
    }
}
