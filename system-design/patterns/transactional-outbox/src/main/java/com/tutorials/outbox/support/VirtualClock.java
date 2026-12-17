package com.tutorials.outbox.support;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A clock that only moves when told to: {@link #advance} for tests and examples,
 * {@link #set} for the discrete-event simulation (which jumps from event to event).
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualClock implements TimeSource {

    private final AtomicLong now;

    /** Starts at 0 ms. */
    public VirtualClock() {
        this(0);
    }

    /**
     * Starts at the given time.
     *
     * @param startMillis the first reading
     */
    public VirtualClock(long startMillis) {
        this.now = new AtomicLong(startMillis);
    }

    @Override
    public long millis() {
        return now.get();
    }

    /**
     * Moves the clock forward.
     *
     * @param ms how far, at least 0
     * @return the new time
     */
    public long advance(long ms) {
        if (ms < 0) {
            throw new IllegalArgumentException("time only moves forward");
        }
        return now.addAndGet(ms);
    }

    /**
     * Jumps to a time that is not in the past.
     *
     * @param millis the new time
     */
    public void set(long millis) {
        if (millis < now.get()) {
            throw new IllegalArgumentException("time only moves forward: " + millis + " < " + now.get());
        }
        now.set(millis);
    }
}
