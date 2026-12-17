package com.tutorials.outbox.order;

/**
 * Load shedding on the outbox backlog, with hysteresis: refuse writes once pending rows
 * reach {@code high}, accept again once they fall to {@code low}.
 *
 * <p>Why refuse at all, when the outbox exists to absorb broker outages? Because the
 * backlog is not free: every pending row is scanned by every claim query, the table and its
 * indexes grow, and a backlog of hours means consumers act on hours-old events. The high
 * mark is sized for the longest outage the business accepts (here, minutes of peak
 * traffic); past it, failing fast is kinder than silently queueing.
 *
 * @author Animesh Kumar Dubey
 */
public final class BackPressure {

    private final long high;
    private final long low;
    private boolean engaged;
    private long refused;

    /**
     * Creates the gate.
     *
     * @param high refuse from this many pending rows
     * @param low  accept again at or below this many
     */
    public BackPressure(long high, long low) {
        if (low < 0 || low > high) {
            throw new IllegalArgumentException("need 0 <= low <= high");
        }
        this.high = high;
        this.low = low;
    }

    /** @return a gate that never refuses */
    public static BackPressure off() {
        return new BackPressure(Long.MAX_VALUE, Long.MAX_VALUE);
    }

    /**
     * @param pending pending outbox rows now
     * @return true if a write may go ahead
     */
    public synchronized boolean admit(long pending) {
        if (engaged && pending <= low) {
            engaged = false;
        } else if (!engaged && pending >= high) {
            engaged = true;
        }
        if (engaged) {
            refused++;
        }
        return !engaged;
    }

    /** @return true while refusing writes */
    public synchronized boolean engaged() {
        return engaged;
    }

    /** @return writes refused so far */
    public synchronized long refused() {
        return refused;
    }
}
