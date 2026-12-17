package com.tutorials.writepolicies.support;

import java.util.Arrays;
import java.util.Random;

/**
 * Zipf-distributed ranks: rank k is drawn with probability proportional to 1 / k^s. With
 * s around 1, a few items get most of the traffic (a product on the home page, a celebrity
 * profile), which is how hot keys and hot cache nodes appear in the simulation.
 *
 * @author Animesh Kumar Dubey
 */
public final class Zipf {

    private final double[] cdf;
    private final Random random;

    /**
     * Creates the distribution.
     *
     * @param n      number of ranks, at least 1
     * @param s      skew exponent, at least 0 (0 is uniform)
     * @param random the source of randomness (seeded for determinism)
     */
    public Zipf(int n, double s, Random random) {
        if (n < 1 || s < 0) {
            throw new IllegalArgumentException("need n >= 1 and s >= 0");
        }
        this.cdf = new double[n];
        double sum = 0;
        for (int k = 1; k <= n; k++) {
            sum += 1 / Math.pow(k, s);
            cdf[k - 1] = sum;
        }
        for (int i = 0; i < n; i++) {
            cdf[i] /= sum;
        }
        this.random = random;
    }

    /** @return a rank in {@code [1, n]} */
    public int next() {
        int i = Arrays.binarySearch(cdf, random.nextDouble());
        int idx = i >= 0 ? i : -i - 1;
        return Math.min(idx, cdf.length - 1) + 1;
    }
}
