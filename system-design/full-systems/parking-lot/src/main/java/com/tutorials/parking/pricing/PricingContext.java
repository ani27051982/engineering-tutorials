package com.tutorials.parking.pricing;

import java.util.ArrayList;
import java.util.List;

/**
 * The working state that the pricing rules read and write, one rule after another.
 *
 * @author Animesh Kumar Dubey
 */
public final class PricingContext {

    /** Entry time. */
    final long entryMillis;
    /** Exit (or quote) time. */
    final long exitMillis;
    /** Local time offset of the site. */
    final int utcOffsetMinutes;
    /** Ticket reported lost. */
    final boolean lost;
    /** Charging energy delivered. */
    final double kWh;
    /** Surge multiplier locked at entry. */
    final double surge;
    /** The stay came from a reservation. */
    final boolean reserved;
    /** Minutes, rounded up. */
    final long minutes;
    /** Price of each 24-hour block of the stay. */
    long[] blocks = new long[0];
    /** Parking total once decided. */
    long parking;
    /** Set by the grace rule: no other parking-time rule applies. */
    boolean free;
    /** Energy. */
    long energy;
    /** Fees. */
    long fees;
    /** Receipt. */
    final List<QuoteLine> lines = new ArrayList<>();

    /**
     * @param entryMillis      entry
     * @param exitMillis       exit
     * @param utcOffsetMinutes site local offset
     * @param lost             lost ticket
     * @param kWh              energy
     * @param surge            multiplier locked at entry
     * @param reserved         from a reservation
     */
    public PricingContext(long entryMillis, long exitMillis, int utcOffsetMinutes, boolean lost, double kWh,
                          double surge, boolean reserved) {
        if (exitMillis < entryMillis) {
            throw new IllegalArgumentException("exit before entry");
        }
        this.entryMillis = entryMillis;
        this.exitMillis = exitMillis;
        this.utcOffsetMinutes = utcOffsetMinutes;
        this.lost = lost;
        this.kWh = Math.max(0, kWh);
        this.surge = surge;
        this.reserved = reserved;
        this.minutes = (exitMillis - entryMillis + 59_999) / 60_000;
    }

    /**
     * @param millis wall time
     * @return local hour of day, 0 to 23
     */
    int localHour(long millis) {
        long localMinutes = Math.floorDiv(millis, 60_000) + utcOffsetMinutes;
        return (int) Math.floorMod(localMinutes / 60, 24);
    }

    void line(String rule, String text, long amount) {
        lines.add(new QuoteLine(rule, text, amount));
    }

    long blocksTotal() {
        long s = 0;
        for (long b : blocks) {
            s += b;
        }
        return s;
    }
}
