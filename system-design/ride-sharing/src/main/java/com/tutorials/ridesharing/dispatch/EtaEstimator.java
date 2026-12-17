package com.tutorials.ridesharing.dispatch;

/**
 * Turns a straight-line distance into a road distance and a driving time (example 3).
 *
 * <p>Real dispatch asks a routing engine for the ETA of each candidate. Without a road
 * graph the usual first approximation is: roads are about 40% longer than the straight
 * line in a grid city ("detour factor" 1.4), and traffic moves at a city average speed.
 * The same two numbers price the trip ({@code FareCalculator}), so a quote and an ETA
 * never disagree about how far a trip is.
 *
 * <p>All arithmetic is in whole metres and seconds; times are rounded <em>up</em> so an
 * ETA of 0.2 s is shown as 1 s, never as "already here".
 *
 * @author Animesh Kumar Dubey
 */
public final class EtaEstimator {

    /** Defaults: detour factor 1.40 and 30 km/h. */
    public static final EtaEstimator CITY = new EtaEstimator(140, 30_000);

    private final long detourPercent;
    private final long metresPerHour;

    /**
     * Creates an estimator.
     *
     * @param detourPercent road distance as a percentage of the straight line (100 or more)
     * @param metresPerHour average driving speed, for example 30,000 for 30 km/h
     */
    public EtaEstimator(long detourPercent, long metresPerHour) {
        if (detourPercent < 100) {
            throw new IllegalArgumentException("detourPercent must be >= 100");
        }
        if (metresPerHour <= 0) {
            throw new IllegalArgumentException("metresPerHour must be > 0");
        }
        this.detourPercent = detourPercent;
        this.metresPerHour = metresPerHour;
    }

    /**
     * @param straightMetres straight-line distance
     * @return estimated road distance in metres (rounded down)
     */
    public long roadMetres(long straightMetres) {
        return straightMetres * detourPercent / 100;
    }

    /**
     * @param roadMetres road distance
     * @return driving time in whole seconds, rounded up
     */
    public long seconds(long roadMetres) {
        return ceilDiv(roadMetres * 3_600, metresPerHour);
    }

    /**
     * @param straightMetres straight-line distance from the driver to the pickup
     * @return the ETA in seconds
     */
    public long etaSeconds(long straightMetres) {
        return seconds(roadMetres(straightMetres));
    }

    /** @return the detour factor in percent */
    public long detourPercent() {
        return detourPercent;
    }

    /** @return the speed in metres per hour */
    public long metresPerHour() {
        return metresPerHour;
    }

    private static long ceilDiv(long a, long b) {
        return (a + b - 1) / b;
    }
}
