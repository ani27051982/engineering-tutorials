package com.tutorials.degradation.core;

/**
 * A circuit breaker over a sliding time window of bucketed outcomes. Timeouts count as
 * failures: for a page with a latency budget a slow answer is as useless as an error.
 *
 * <ul>
 *   <li>CLOSED: calls pass; when the window holds at least {@code minCalls} outcomes and the
 *       failure rate reaches the threshold, it opens.</li>
 *   <li>OPEN: calls are refused at once, so the page goes straight to its fallback, spends
 *       none of its budget waiting, and the struggling dependency gets no load.</li>
 *   <li>HALF_OPEN: after {@code openMicros}, {@code probes} calls are let through; all must
 *       succeed to close it, one failure opens it again.</li>
 * </ul>
 * Answers that arrive while it is open are ignored (they belong to calls made before it
 * opened). Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class Breaker {

    /** The three states. */
    public enum State {
        /** Calls pass. */
        CLOSED,
        /** Calls refused. */
        OPEN,
        /** A few probes pass. */
        HALF_OPEN
    }

    /** Receives every state change. */
    public interface Listener {
        /**
         * @param key       the breaker's key
         * @param from      old state
         * @param to        new state
         * @param nowMicros when
         */
        void changed(String key, State from, State to, long nowMicros);
    }

    private final String key;
    private final int minCalls;
    private final double failureRate;
    private final long openMicros;
    private final int probes;
    private final long bucketMicros;
    private final long[] bucketId;
    private final int[] ok;
    private final int[] failed;
    private final Listener listener;

    private State state = State.CLOSED;
    private long openedAt;
    private int probesIssued;
    private int probeSuccesses;
    private long opens;
    private long refused;

    /**
     * @param key      name used in logs and metrics
     * @param cfg      thresholds and window
     * @param listener state-change listener (may be null)
     */
    public Breaker(String key, Config cfg, Listener listener) {
        this.key = key;
        this.minCalls = cfg.breakerMinCalls;
        this.failureRate = cfg.breakerFailureRate;
        this.openMicros = cfg.breakerOpenMicros;
        this.probes = cfg.breakerProbes;
        this.bucketMicros = cfg.breakerBucketMicros;
        this.bucketId = new long[cfg.breakerBuckets];
        this.ok = new int[cfg.breakerBuckets];
        this.failed = new int[cfg.breakerBuckets];
        java.util.Arrays.fill(bucketId, -1);
        this.listener = listener;
    }

    /**
     * Asks to make a call.
     *
     * @param nowMicros current time
     * @return true if the call may go ahead
     */
    public synchronized boolean allow(long nowMicros) {
        if (state == State.OPEN) {
            if (nowMicros - openedAt < openMicros) {
                refused++;
                return false;
            }
            move(State.HALF_OPEN, nowMicros);
            probesIssued = 0;
            probeSuccesses = 0;
        }
        if (state == State.HALF_OPEN) {
            if (probesIssued >= probes) {
                refused++;
                return false;
            }
            probesIssued++;
        }
        return true;
    }

    /**
     * Hands back a permission that {@link #allow} gave for a call that was then not made
     * (the page ran out of budget first), so a half-open breaker does not wait for a probe
     * that will never report.
     */
    public synchronized void release() {
        if (state == State.HALF_OPEN && probesIssued > probeSuccesses) {
            probesIssued--;
        }
    }

    /**
     * Records the outcome of a call that {@link #allow} let through.
     *
     * @param nowMicros when it finished
     * @param success   true if it answered in time
     */
    public synchronized void record(long nowMicros, boolean success) {
        switch (state) {
            case OPEN -> {
                // a call made before the breaker opened; ignore it
            }
            case HALF_OPEN -> {
                if (!success) {
                    open(nowMicros);
                } else if (++probeSuccesses >= probes) {
                    java.util.Arrays.fill(bucketId, -1);
                    move(State.CLOSED, nowMicros);
                }
            }
            case CLOSED -> {
                long id = nowMicros / bucketMicros;
                int i = (int) Math.floorMod(id, (long) bucketId.length);
                if (bucketId[i] != id) {
                    bucketId[i] = id;
                    ok[i] = 0;
                    failed[i] = 0;
                }
                if (success) {
                    ok[i]++;
                } else {
                    failed[i]++;
                }
                if (!success) {
                    long total = 0;
                    long bad = 0;
                    for (int b = 0; b < bucketId.length; b++) {
                        if (bucketId[b] > id - bucketId.length) {
                            total += ok[b] + failed[b];
                            bad += failed[b];
                        }
                    }
                    if (total >= minCalls && bad >= failureRate * total) {
                        open(nowMicros);
                    }
                }
            }
            default -> throw new IllegalStateException();
        }
    }

    private void open(long nowMicros) {
        openedAt = nowMicros;
        opens++;
        move(State.OPEN, nowMicros);
    }

    private void move(State to, long nowMicros) {
        State from = state;
        state = to;
        if (listener != null && from != to) {
            listener.changed(key, from, to, nowMicros);
        }
    }

    /** @return the key */
    public String key() {
        return key;
    }

    /** @return the current state (an expired OPEN still reads OPEN until the next call) */
    public synchronized State state() {
        return state;
    }

    /** @return how many times it opened */
    public synchronized long opens() {
        return opens;
    }

    /** @return calls refused while open or half-open */
    public synchronized long refused() {
        return refused;
    }
}
