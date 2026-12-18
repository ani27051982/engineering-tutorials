// Author: Animesh Kumar Dubey
package com.tutorials.tickets.core;

import java.util.SplittableRandom;

/**
 * Random draws that are the same on every machine: {@code StrictMath} only, so a golden
 * file does not change with the CPU or the JIT.
 *
 * @author Animesh Kumar Dubey
 */
public final class Rand {

    private Rand() {
    }

    /**
     * A standard normal draw (Box-Muller, one of the pair).
     *
     * @param rnd source
     * @return the draw
     */
    public static double gaussian(SplittableRandom rnd) {
        double u1 = 1 - rnd.nextDouble();
        double u2 = rnd.nextDouble();
        return StrictMath.sqrt(-2 * StrictMath.log(u1)) * StrictMath.cos(2 * StrictMath.PI * u2);
    }

    /**
     * @param rnd       source
     * @param medianSec median in seconds
     * @param sigma     spread of the log
     * @return a log-normal duration in microseconds
     */
    public static long logNormalMicros(SplittableRandom rnd, double medianSec, double sigma) {
        return Math.round(medianSec * StrictMath.exp(sigma * gaussian(rnd)) * 1e6);
    }

    /**
     * @param rnd     source
     * @param meanSec mean in seconds
     * @return an exponential duration in microseconds
     */
    public static long exponentialMicros(SplittableRandom rnd, double meanSec) {
        return Math.round(-StrictMath.log(1 - rnd.nextDouble()) * meanSec * 1e6);
    }
}
