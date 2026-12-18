package com.tutorials.parking.pricing;

/**
 * A site's prices, in minor units (cents). One row of a {@code tariffs} table, versioned so a
 * ticket is always priced with the tariff that was in force when it entered.
 *
 * @param graceMinutes        a stay this short is free (drop-off, wrong turn)
 * @param firstHourMinor      price of the first started hour
 * @param hours2to3Minor      price of each started hour from the 2nd to the 3rd
 * @param laterHourMinor      price of each started hour after the 3rd
 * @param dailyCapMinor       most a 24-hour period can cost (before EV energy and fees)
 * @param nightStartHour      night tariff applies to entries from this local hour...
 * @param nightEntryEndHour   ...up to (not including) this local hour after midnight
 * @param nightExitByHour     ...if the car leaves before this local hour
 * @param nightFlatMinor      flat night price
 * @param lostTicketMinor     minimum charge for a lost ticket
 * @param evPerKwhMinor       charging energy per kWh
 * @param surgeAt             occupancy thresholds (ascending) at which surge steps up
 * @param surgeMultiplier     multiplier for each threshold
 * @param paidGraceMinutes    after paying at a pay station, minutes to reach the exit
 * @param reservationFeeMinor booking fee of a reservation
 * @param noShowFeeMinor      charged when a reservation is not used
 * @author Animesh Kumar Dubey
 */
public record Tariff(int graceMinutes, long firstHourMinor, long hours2to3Minor, long laterHourMinor,
                     long dailyCapMinor, int nightStartHour, int nightEntryEndHour, int nightExitByHour,
                     long nightFlatMinor, long lostTicketMinor, long evPerKwhMinor, double[] surgeAt,
                     double[] surgeMultiplier, int paidGraceMinutes, long reservationFeeMinor, long noShowFeeMinor) {

    /** Validates. */
    public Tariff {
        if (surgeAt.length != surgeMultiplier.length) {
            throw new IllegalArgumentException("one multiplier per surge threshold");
        }
        surgeAt = surgeAt.clone();
        surgeMultiplier = surgeMultiplier.clone();
    }

    /**
     * The tariff of the examples: 10 free minutes; 4.00 for the first hour, 3.00 for hours 2
     * and 3, 2.50 after; at most 24.00 a day; 9.00 flat for a night (in 18:00 to 02:00, out
     * by 08:00); lost ticket at least 30.00; 0.35 per kWh; surge x1.15 from 70% occupancy,
     * x1.30 from 85%, x1.50 from 95%; 15 minutes to leave after paying; reservation 2.00,
     * no-show 5.00.
     *
     * @return the standard tariff
     */
    public static Tariff standard() {
        return new Tariff(10, 400, 300, 250, 2_400, 18, 2, 8, 900, 3_000, 35,
                new double[] {0.70, 0.85, 0.95}, new double[] {1.15, 1.30, 1.50}, 15, 200, 500);
    }

    /**
     * @param minutes new grace period
     * @return the same tariff with another grace period (the demo server uses 0 so every
     *         exit in the HTTP load run is charged)
     */
    public Tariff withGraceMinutes(int minutes) {
        return new Tariff(minutes, firstHourMinor, hours2to3Minor, laterHourMinor, dailyCapMinor, nightStartHour,
                nightEntryEndHour, nightExitByHour, nightFlatMinor, lostTicketMinor, evPerKwhMinor, surgeAt,
                surgeMultiplier, paidGraceMinutes, reservationFeeMinor, noShowFeeMinor);
    }

    /**
     * @param occupancy share of the site's spots taken, 0 to 1
     * @return the surge multiplier for a car entering now
     */
    public double surgeFor(double occupancy) {
        double m = 1.0;
        for (int i = 0; i < surgeAt.length; i++) {
            if (occupancy >= surgeAt[i]) {
                m = surgeMultiplier[i];
            }
        }
        return m;
    }

    /**
     * @param hours started hours in one day block
     * @return the tiered price of those hours, before surge and cap
     */
    public long tiered(long hours) {
        if (hours <= 0) {
            return 0;
        }
        long p = firstHourMinor;
        p += Math.min(Math.max(hours - 1, 0), 2) * hours2to3Minor;
        p += Math.max(hours - 3, 0) * laterHourMinor;
        return p;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Tariff t && t.toString().equals(toString());
    }

    @Override
    public int hashCode() {
        return toString().hashCode();
    }

    @Override
    public String toString() {
        return "Tariff[grace " + graceMinutes + " min, " + firstHourMinor + "/" + hours2to3Minor + "/" + laterHourMinor
                + ", cap " + dailyCapMinor + ", night " + nightFlatMinor + ", lost " + lostTicketMinor + ", ev "
                + evPerKwhMinor + "/kWh, surge " + java.util.Arrays.toString(surgeAt) + " "
                + java.util.Arrays.toString(surgeMultiplier) + "]";
    }
}
