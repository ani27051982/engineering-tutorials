// Author: Animesh Kumar Dubey
package com.tutorials.tickets.core;

import java.util.SplittableRandom;

/**
 * Draws ranks 0..n-1 with probability proportional to {@code 1 / (rank + 1)^s}: a few keys
 * get most of the traffic, as user ids, tenant ids and product ids do in practice.
 *
 * @author Animesh Kumar Dubey
 */
public final class Zipf {

    private final double[] cdf;

    /**
     * @param n number of keys
     * @param s skew; 0 is uniform, 1 is the classic Zipf
     */
    public Zipf(int n, double s) {
        if (n < 1) {
            throw new IllegalArgumentException("n must be >= 1");
        }
        cdf = new double[n];
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += 1.0 / StrictMath.pow(i + 1, s);
            cdf[i] = sum;
        }
        for (int i = 0; i < n; i++) {
            cdf[i] /= sum;
        }
    }

    /**
     * @param rnd random source
     * @return a rank, 0 being the most popular
     */
    public int next(SplittableRandom rnd) {
        double u = rnd.nextDouble();
        int lo = 0;
        int hi = cdf.length - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (cdf[mid] < u) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * @param rank a rank
     * @return its probability
     */
    public double probability(int rank) {
        return rank == 0 ? cdf[0] : cdf[rank] - cdf[rank - 1];
    }
}
