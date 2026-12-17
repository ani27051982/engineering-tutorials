package com.tutorials.ridesharing.pricing;

import com.tutorials.ridesharing.dispatch.EtaEstimator;
import com.tutorials.ridesharing.geo.Distance;
import com.tutorials.ridesharing.geo.GeoPoint;

/**
 * Computes an upfront fare (example 5).
 *
 * <pre>
 *   road     = straight line x detour factor           (EtaEstimator)
 *   time     = road / average speed, rounded up
 *   subtotal = base + road(km) x perKm + time(min) x perMinute
 *   total    = max(minimum, round(subtotal x surge / 100))
 * </pre>
 * Every intermediate value is an integer; each part is rounded down to a whole cent
 * and only the surge multiplication rounds half up.
 *
 * @author Animesh Kumar Dubey
 */
public final class FareCalculator {

    private final FareSchedule schedule;
    private final EtaEstimator roads;

    /**
     * @param schedule the rate card
     * @param roads    the detour factor and speed shared with the ETA
     */
    public FareCalculator(FareSchedule schedule, EtaEstimator roads) {
        this.schedule = schedule;
        this.roads = roads;
    }

    /**
     * @param pickup       start
     * @param dropoff      end
     * @param surgeCell    the pickup's surge cell (recorded on the quote)
     * @param surgePercent multiplier in percent
     * @return the quote
     */
    public FareQuote quote(GeoPoint pickup, GeoPoint dropoff, String surgeCell, long surgePercent) {
        if (surgePercent < 100) {
            throw new IllegalArgumentException("surgePercent must be >= 100");
        }
        long straight = Distance.metres(pickup, dropoff);
        long road = roads.roadMetres(straight);
        long seconds = roads.seconds(road);
        long distanceCents = road * schedule.perKmCents() / 1_000;
        long timeCents = seconds * schedule.perMinuteCents() / 60;
        long subtotal = schedule.baseCents() + distanceCents + timeCents;
        long surged = (subtotal * surgePercent + 50) / 100;
        long total = Math.max(schedule.minimumCents(), surged);
        return new FareQuote(surgeCell, straight, road, seconds, schedule.baseCents(), distanceCents, timeCents,
                surgePercent, total);
    }

    /** @return the rate card */
    public FareSchedule schedule() {
        return schedule;
    }
}
