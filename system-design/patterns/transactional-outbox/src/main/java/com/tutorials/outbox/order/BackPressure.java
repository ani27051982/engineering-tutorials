package com.tutorials.outbox.order;

/**
 * Load shedding on the outbox backlog, with hysteresis: refuse writes once pending rows
 * reach {@code high}, accept again once they fall to {@code low}.
 *
 * <p>Why refuse at all, when the outbox exists to absorb broker outages? Because the
 * backlog is not free: the table and its indexes grow (in CDC mode the log does), a claim
 * query has to step over every row it may not take yet, and a backlog of hours means
 * consumers act on hours-old events. Size the high mark for the longest outage the business
 * accepts (the service's default of 50,000 is only about 17 s of 3,000 events/s); past it,
 * failing fast is kinder than silently queueing.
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
        if (refusing(pending)) {
            refused++;
        }
        return !engaged;
    }

    /**
     * Brings the gate up to date with the backlog without counting a refusal. Metrics read the
     * gate through this: if only writes moved it, it would look closed for as long as no
     * client writes, however empty the outbox is.
     *
     * @param pending pending outbox rows now
     * @return true if a write would be refused now
     */
    public synchronized boolean refusing(long pending) {
        if (engaged && pending <= low) {
            engaged = false;
        } else if (!engaged && pending >= high) {
            engaged = true;
        }
        return engaged;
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
