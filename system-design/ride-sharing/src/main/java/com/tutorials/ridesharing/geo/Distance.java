package com.tutorials.ridesharing.geo;

/**
 * Integer distance approximation for ranking nearby drivers (example 2).
 *
 * <p>Inside a city, the Earth is flat enough: an <em>equirectangular projection</em>
 * turns degrees into metres with one multiplication per axis.
 * <pre>
 *   dy = dLat x 111,195 m             (one degree of latitude on a 6,371 km sphere)
 *   dx = dLon x 111,195 m x cos(lat)  (meridians converge towards the poles)
 *   d  = sqrt(dx^2 + dy^2)
 * </pre>
 * Everything after the cosine is integer arithmetic on micro-degrees, so ranking is
 * exact and repeatable (no floating-point ties that differ by platform). The cosine
 * comes from a 91-entry table in 16-bit fixed point (built once with {@link StrictMath},
 * which gives the same bits on every JVM), linearly interpolated between whole degrees.
 *
 * <p>Accuracy: the projection error is far below 0.1% over 10 km away from the poles,
 * which is much smaller than the gap between straight-line and road distance, so the
 * ETA model multiplies by a road factor anyway. Use haversine or a road graph for long
 * distances or real routing.
 *
 * @author Animesh Kumar Dubey
 */
public final class Distance {

    /** Metres per degree of latitude on a sphere of radius 6,371,008.8 m. */
    public static final long METRES_PER_DEGREE = 111_195;

    private static final long[] COS_Q16 = new long[91];

    static {
        for (int d = 0; d <= 90; d++) {
            COS_Q16[d] = Math.round(StrictMath.cos(StrictMath.toRadians(d)) * 65_536);
        }
    }

    private Distance() {
    }

    /**
     * cos(latitude) in 16-bit fixed point (65,536 = 1.0).
     *
     * @param latE6 latitude in micro-degrees
     * @return the cosine scaled by 65,536
     */
    public static long cosQ16(long latE6) {
        long abs = Math.min(Math.abs(latE6), 90_000_000);
        int degree = (int) (abs / 1_000_000);
        long frac = abs % 1_000_000;
        if (degree == 90) {
            return COS_Q16[90];
        }
        return COS_Q16[degree] + (COS_Q16[degree + 1] - COS_Q16[degree]) * frac / 1_000_000;
    }

    /**
     * Squared distance in square metres, enough for comparing candidates (no square root).
     *
     * @param a first point
     * @param b second point
     * @return dx^2 + dy^2 in m^2
     */
    public static long squaredMetres(GeoPoint a, GeoPoint b) {
        long dLat = b.latE6() - a.latE6();
        long dLon = b.lonE6() - a.lonE6();
        // Take the short way round the antimeridian.
        if (dLon > 180_000_000) {
            dLon -= 360_000_000;
        } else if (dLon < -180_000_000) {
            dLon += 360_000_000;
        }
        long meanLat = (a.latE6() + b.latE6()) / 2;
        long dy = dLat * METRES_PER_DEGREE / 1_000_000;
        // dLon * 111,195 <= 2e13 and * 65,536 <= 1.3e18: still inside a long.
        long dx = dLon * METRES_PER_DEGREE * cosQ16(meanLat) / 65_536 / 1_000_000;
        return dx * dx + dy * dy;
    }

    /**
     * Distance in whole metres (rounded down).
     *
     * @param a first point
     * @param b second point
     * @return metres
     */
    public static long metres(GeoPoint a, GeoPoint b) {
        return isqrt(squaredMetres(a, b));
    }

    /**
     * Integer square root: the largest r with r*r <= n.
     *
     * @param n a non-negative number
     * @return floor(sqrt(n))
     */
    public static long isqrt(long n) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be >= 0");
        }
        long r = (long) Math.sqrt((double) n);
        // The double estimate can be one off either way for large n; fix it up exactly.
        // Compare with division, not r * r: near Long.MAX_VALUE the square overflows,
        // turns negative and the loop would never end.
        while (r > 0 && r > n / r) {
            r--;
        }
        while (r + 1 <= n / (r + 1)) {
            r++;
        }
        return r;
    }
}
