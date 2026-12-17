package com.tutorials.ridesharing.pricing;

/**
 * An upfront price, shown before the rider confirms (example 5). All money is in cents.
 *
 * @param surgeCell           the geohash cell whose surge applied (the pickup's cell)
 * @param straightMetres      straight-line pickup-to-dropoff distance
 * @param roadMetres          estimated road distance
 * @param durationSeconds     estimated driving time
 * @param baseCents           fixed part
 * @param distanceCents       per-kilometre part
 * @param timeCents           per-minute part
 * @param surgePercent        multiplier in percent (100 = no surge, 150 = 1.5x)
 * @param totalCents          what the rider pays: subtotal x surge, at least the minimum fare
 *
 * @author Animesh Kumar Dubey
 */
public record FareQuote(String surgeCell, long straightMetres, long roadMetres, long durationSeconds,
                        long baseCents, long distanceCents, long timeCents, long surgePercent, long totalCents) {

    /** @return base + distance + time, before surge and the minimum fare */
    public long subtotalCents() {
        return baseCents + distanceCents + timeCents;
    }
}
