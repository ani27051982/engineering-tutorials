package com.tutorials.changelog.support;

/**
 * A clock in microseconds that moves only when it is told to. It starts at 1 s.
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualClock implements TimeSource {

    private long now = 1_000_000;

    @Override
    public synchronized long micros() {
        return now;
    }

    /**
     * Moves the clock forward.
     *
     * @param micros how far, at least 0
     */
    public synchronized void advance(long micros) {
        if (micros < 0) {
            throw new IllegalArgumentException("time only moves forward");
        }
        now += micros;
    }

    /**
     * Jumps to a time that is not in the past.
     *
     * @param micros the new time
     */
    public synchronized void set(long micros) {
        advance(micros - now);
    }
}
