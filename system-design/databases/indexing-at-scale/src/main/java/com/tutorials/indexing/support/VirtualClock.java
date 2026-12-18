package com.tutorials.indexing.support;

/**
 * A clock that only moves when told to. Tests and the simulation advance it explicitly.
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualClock implements TimeSource {

    private long now;

    @Override
    public synchronized long nowMicros() {
        return now;
    }

    /**
     * Moves forward.
     *
     * @param micros how far, at least 0
     */
    public synchronized void advance(long micros) {
        if (micros < 0) {
            throw new IllegalArgumentException("time does not go back");
        }
        now += micros;
    }

    /**
     * Jumps to a later instant (no-op if it is in the past).
     *
     * @param micros the instant
     */
    public synchronized void advanceTo(long micros) {
        now = Math.max(now, micros);
    }
}
