package com.tutorials.changelog.support;

import java.util.Arrays;
import java.util.Random;

/**
 * Zipf-distributed ranks: rank k is drawn with probability proportional to 1 / k^s, so a few
 * items get most of the traffic, as in a real catalogue.
 *
 * @author Animesh Kumar Dubey
 */
public final class Zipf {

    private final double[] cumulative;
    private final Random random;

    /**
     * Creates the distribution.
     *
     * @param n      number of ranks, at least 1
     * @param s      skew exponent, 0 is uniform
     * @param random seeded source of randomness
     */
    public Zipf(int n, double s, Random random) {
        this.cumulative = new double[n];
        this.random = random;
        double sum = 0;
        for (int k = 1; k <= n; k++) {
            sum += 1 / Math.pow(k, s);
            cumulative[k - 1] = sum;
        }
    }

    /** @return a rank in {@code [1, n]} */
    public int next() {
        double target = random.nextDouble() * cumulative[cumulative.length - 1];
        int i = Arrays.binarySearch(cumulative, target);
        return (i >= 0 ? i : -i - 1) + 1;
    }
}
