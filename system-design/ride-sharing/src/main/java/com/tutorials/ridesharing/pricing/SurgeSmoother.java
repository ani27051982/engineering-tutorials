package com.tutorials.ridesharing.pricing;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Turns a noisy raw surge multiplier into a published one that does not flap.
 *
 * <p>The raw multiplier ({@link SurgePricer#multiplierPercent}) follows every request and
 * every driver going on a trip, so in a busy cell it jumps up and down every few seconds.
 * A price that changes between opening the app and pressing "Request" makes riders refresh
 * and re-request (more demand, more surge), and drivers chase zones that are already gone.
 * Three steps, per cell:
 * <ol>
 *   <li><b>Exponential moving average</b> of the raw value:
 *       {@code avg = alpha x raw + (1 - alpha) x avg}. A small alpha reacts slowly.</li>
 *   <li><b>Hysteresis</b>: the published value moves only when the average, rounded down to a
 *       step of 10, is at least {@code band} percentage points away from it (a dead band
 *       around the current price). The way back to 100 has no band: 110 or 120 is closer to
 *       100 than a band of 30, so with it the last bit of surge would stay for ever after the
 *       crowd has gone.</li>
 *   <li><b>Minimum hold</b>: a published value stays at least {@code minHold}, so a price a
 *       rider was shown is still valid when they confirm.</li>
 * </ol>
 * The published value is rounded down to a step of 10 and clamped to {@code [100, cap]}.
 *
 * @author Animesh Kumar Dubey
 */
public final class SurgeSmoother {

    private static final class CellState {
        double average = 100;
        long published = 100;
        Instant changedAt = Instant.MIN;
        int changes;
    }

    private final double alpha;
    private final long band;
    private final Duration minHold;
    private final long capPercent;
    private final Map<String, CellState> cells = new HashMap<>();

    /**
     * @param alpha      weight of the newest raw value, in (0, 1]; 1 means no averaging
     * @param band       dead band in percentage points (0 publishes every change)
     * @param minHold    shortest time between two published changes
     * @param capPercent highest published multiplier
     */
    public SurgeSmoother(double alpha, long band, Duration minHold, long capPercent) {
        if (!(alpha > 0 && alpha <= 1)) {
            throw new IllegalArgumentException("alpha must be in (0, 1]");
        }
        if (band < 0 || minHold.isNegative()) {
            throw new IllegalArgumentException("band and minHold must be >= 0");
        }
        this.alpha = alpha;
        this.band = band;
        this.minHold = minHold;
        this.capPercent = capPercent;
    }

    /**
     * A smoother that publishes the raw value unchanged (the "no smoothing" baseline).
     *
     * @param capPercent the cap
     * @return the pass-through smoother
     */
    public static SurgeSmoother passThrough(long capPercent) {
        return new SurgeSmoother(1.0, 0, Duration.ZERO, capPercent);
    }

    /**
     * Feeds one raw sample and returns the published multiplier.
     *
     * @param cell       the surge cell
     * @param rawPercent the raw multiplier now
     * @param now        the sample time
     * @return the published multiplier in percent
     */
    public synchronized long update(String cell, long rawPercent, Instant now) {
        CellState s = cells.computeIfAbsent(cell, c -> new CellState());
        s.average = alpha * rawPercent + (1 - alpha) * s.average;
        long candidate = Math.max(100, Math.min(capPercent, (long) Math.floor(s.average) / 10 * 10));
        boolean farEnough = Math.abs(candidate - s.published) >= Math.max(band, 1)
                || (candidate == 100 && s.published > 100);
        boolean heldLongEnough = !now.isBefore(s.changedAt.plus(minHold));
        if (farEnough && heldLongEnough) {
            s.published = candidate;
            s.changedAt = now;
            s.changes++;
        }
        return s.published;
    }

    /**
     * @param cell the surge cell
     * @return the current published multiplier (100 for an unknown cell)
     */
    public synchronized long published(String cell) {
        CellState s = cells.get(cell);
        return s == null ? 100 : s.published;
    }

    /**
     * @param cell the surge cell
     * @return how many times the published value changed
     */
    public synchronized int changes(String cell) {
        CellState s = cells.get(cell);
        return s == null ? 0 : s.changes;
    }
}
