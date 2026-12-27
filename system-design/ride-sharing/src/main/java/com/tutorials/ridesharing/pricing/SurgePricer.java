package com.tutorials.ridesharing.pricing;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Surge pricing per geohash cell from supply and demand (example 5).
 *
 * <p>Demand is the number of ride requests in the cell during the last
 * {@code window} (a sliding window on the injected clock); supply is the number of
 * available drivers in the cell right now. The multiplier, in percent:
 * <pre>
 *   ratio = demand x 100 / supply                     (percent; supply 0 -> cap)
 *   surge = 100 + (ratio - 100) / 2   when ratio > 100, else 100
 *   then round down to a step of 10 and clamp to [100, cap]
 * </pre>
 * Halving the excess damps the price signal (3x demand gives 2.0x, not 3.0x); the step
 * keeps the price from flickering with every single request; the cap bounds what a
 * rider can be asked to pay. The formula is a teaching model, not any company's.
 *
 * <p>Cells are coarser than the driver index (precision 5, about 4.9 km at the equator, by default),
 * because a surge zone must contain enough drivers for the ratio to mean anything.
 *
 * @author Animesh Kumar Dubey
 */
public final class SurgePricer {

    /** Surge never goes above this, in percent. */
    public static final long DEFAULT_CAP_PERCENT = 300;

    private final Clock clock;
    private final Duration window;
    private final long capPercent;
    private final Map<String, Deque<Instant>> requests = new HashMap<>();
    private Instant nextSweep = Instant.MIN;

    /**
     * Creates a pricer.
     *
     * @param clock      injected clock (the demand window)
     * @param window     how far back requests count as demand, for example 5 minutes
     * @param capPercent the highest multiplier, in percent (at least 100)
     */
    public SurgePricer(Clock clock, Duration window, long capPercent) {
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("window must be positive");
        }
        if (capPercent < 100) {
            throw new IllegalArgumentException("capPercent must be >= 100");
        }
        this.clock = clock;
        this.window = window;
        this.capPercent = capPercent;
    }

    /**
     * The pure formula, exposed for tests and the diagram.
     *
     * @param demand     requests in the window
     * @param supply     available drivers
     * @param capPercent the cap
     * @return the multiplier in percent
     */
    public static long multiplierPercent(long demand, long supply, long capPercent) {
        if (demand < 0 || supply < 0) {
            throw new IllegalArgumentException("demand and supply must be >= 0");
        }
        if (demand == 0) {
            return 100;
        }
        if (supply == 0) {
            return capPercent; // riders waiting and no car: the most the rules allow, never a division by zero
        }
        long ratio = demand * 100 / supply;
        long surge = ratio > 100 ? 100 + (ratio - 100) / 2 : 100;
        surge = surge / 10 * 10;
        return Math.max(100, Math.min(capPercent, surge));
    }

    /**
     * Counts one ride request as demand in a cell. Once per window it also drops the cells
     * nobody asked about again, so the map holds the cells of about two windows, not of all time.
     *
     * @param cell the pickup's surge cell
     */
    public synchronized void recordRequest(String cell) {
        Instant now = clock.instant();
        if (!now.isBefore(nextSweep)) {
            List.copyOf(requests.keySet()).forEach(this::demand);
            nextSweep = now.plus(window);
        }
        requests.computeIfAbsent(cell, c -> new ArrayDeque<>()).addLast(now);
    }

    /** @return the cells held in memory, some of them perhaps without a request in the window */
    public synchronized int trackedCells() {
        return requests.size();
    }

    /**
     * @param cell a surge cell
     * @return requests in the cell during the window ending now
     */
    public synchronized long demand(String cell) {
        Deque<Instant> q = requests.get(cell);
        if (q == null) {
            return 0;
        }
        // The window slides: requests at or before now - window no longer count.
        Instant cutoff = clock.instant().minus(window);
        while (!q.isEmpty() && !q.peekFirst().isAfter(cutoff)) {
            q.removeFirst();
        }
        if (q.isEmpty()) {
            requests.remove(cell);
            return 0;
        }
        return q.size();
    }

    /**
     * @param cell   a surge cell
     * @param supply available drivers in it now
     * @return demand, supply and the multiplier
     */
    public SurgeSnapshot snapshot(String cell, long supply) {
        long demand = demand(cell);
        return new SurgeSnapshot(cell, demand, supply, multiplierPercent(demand, supply, capPercent));
    }

    /** @return demand per cell (only cells with requests in the window), sorted */
    public synchronized Map<String, Long> demandByCell() {
        Map<String, Long> out = new TreeMap<>();
        for (String cell : new TreeMap<>(requests).keySet()) {
            long d = demand(cell);
            if (d > 0) {
                out.put(cell, d);
            }
        }
        return out;
    }

    /** @return the cap in percent */
    public long capPercent() {
        return capPercent;
    }
}
