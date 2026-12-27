package com.tutorials.ridesharing.pricing;

/**
 * The rate card (example 5). Integer cents everywhere: the distance part and the time part
 * are each rounded down to a whole cent and the surged total is rounded half up (see
 * {@link FareCalculator}), so the same trip always costs the same.
 *
 * @param baseCents         charged on every trip
 * @param perKmCents        per kilometre of estimated road distance
 * @param perMinuteCents    per minute of estimated driving time
 * @param minimumCents      floor for the total
 *
 * @author Animesh Kumar Dubey
 */
public record FareSchedule(long baseCents, long perKmCents, long perMinuteCents, long minimumCents) {

    /** Example city rates: 2.50 base, 1.20/km, 0.30/min, 7.00 minimum. */
    public static final FareSchedule CITY = new FareSchedule(250, 120, 30, 700);

    /** Rejects negative rates. */
    public FareSchedule {
        if (baseCents < 0 || perKmCents < 0 || perMinuteCents < 0 || minimumCents < 0) {
            throw new IllegalArgumentException("rates must be >= 0");
        }
    }
}
