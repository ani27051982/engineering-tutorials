package com.tutorials.parking.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A clock that only moves when told to. It keeps microseconds so that simulated latencies
 * (a 1 ms database round trip) are visible; {@link #nowMillis()} truncates.
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualClock implements Clock {

    private final long epochMillis;
    private final AtomicLong micros = new AtomicLong();

    /**
     * @param epochMillis wall time at virtual time zero
     */
    public VirtualClock(long epochMillis) {
        this.epochMillis = epochMillis;
    }

    @Override
    public long nowMillis() {
        return epochMillis + micros.get() / 1000;
    }

    /** @return microseconds since virtual time zero */
    public long micros() {
        return micros.get();
    }

    /**
     * Moves the clock to an absolute virtual time; never backwards.
     *
     * @param t microseconds since virtual time zero
     */
    public void setMicros(long t) {
        micros.accumulateAndGet(t, Math::max);
    }

    /**
     * Moves the clock forward.
     *
     * @param d microseconds
     */
    public void advanceMicros(long d) {
        if (d < 0) {
            throw new IllegalArgumentException("time only moves forward");
        }
        micros.addAndGet(d);
    }

    /**
     * Moves the clock forward.
     *
     * @param seconds seconds
     */
    public void advanceSeconds(long seconds) {
        advanceMicros(seconds * 1_000_000L);
    }

    /** @return wall time at virtual time zero */
    public long epochMillis() {
        return epochMillis;
    }
}
