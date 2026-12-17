package com.tutorials.writepolicies.support;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A clock in microseconds that only moves when told to: {@link #advance} for tests and
 * examples, {@link #set} for the discrete-event simulation (which jumps from event to
 * event).
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualClock implements TimeSource {

    private final AtomicLong now;

    /** Starts at 1 s (1,000,000 us), so a time of 0 never looks like "unset". */
    public VirtualClock() {
        this(1_000_000);
    }

    /**
     * Starts at the given time.
     *
     * @param startMicros the first reading
     */
    public VirtualClock(long startMicros) {
        this.now = new AtomicLong(startMicros);
    }

    @Override
    public long micros() {
        return now.get();
    }

    /**
     * Moves the clock forward.
     *
     * @param micros how far, at least 0
     * @return the new time
     */
    public long advance(long micros) {
        if (micros < 0) {
            throw new IllegalArgumentException("time only moves forward");
        }
        return now.addAndGet(micros);
    }

    /**
     * Moves the clock forward by whole milliseconds.
     *
     * @param ms how far
     * @return the new time in microseconds
     */
    public long advanceMillis(long ms) {
        return advance(ms * 1_000);
    }

    /**
     * Jumps to a time that is not in the past.
     *
     * @param micros the new time
     */
    public void set(long micros) {
        if (micros < now.get()) {
            throw new IllegalArgumentException("time only moves forward: " + micros + " < " + now.get());
        }
        now.set(micros);
    }
}
