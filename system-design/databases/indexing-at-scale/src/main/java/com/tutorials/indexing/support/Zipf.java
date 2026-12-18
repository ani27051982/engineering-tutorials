package com.tutorials.indexing.support;

import java.util.SplittableRandom;

/**
 * Zipf-distributed ranks 1..n: rank r is drawn with probability proportional to {@code 1 / r^s}.
 * With s around 1, a few users (or keys) get most of the traffic, as on real sites.
 *
 * @author Animesh Kumar Dubey
 */
public final class Zipf {

    private final double[] cdf;

    /**
     * Precomputes the distribution.
     *
     * @param n number of ranks
     * @param s skew, 0 for uniform
     */
    public Zipf(int n, double s) {
        cdf = new double[n];
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += 1 / Math.pow(i + 1, s);
            cdf[i] = sum;
        }
        for (int i = 0; i < n; i++) {
            cdf[i] /= sum;
        }
    }

    /**
     * Draws a rank.
     *
     * @param rng the random source
     * @return 1 to n
     */
    public int next(SplittableRandom rng) {
        double u = rng.nextDouble();
        int i = java.util.Arrays.binarySearch(cdf, u);
        return (i >= 0 ? i : -i - 1) + 1;
    }
}
