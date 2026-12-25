package com.tutorials.controlplane.support;

/**
 * A clock that moves only when somebody moves it.
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualClock implements TimeSource {

    private long now;

    /**
     * Creates a clock.
     *
     * @param startMs the first time it shows
     */
    public VirtualClock(long startMs) {
        this.now = startMs;
    }

    @Override
    public synchronized long nowMs() {
        return now;
    }

    /**
     * Lets time pass.
     *
     * @param ms how much, not negative
     */
    public synchronized void advance(long ms) {
        if (ms < 0) {
            throw new IllegalArgumentException("time does not go back: " + ms);
        }
        now += ms;
    }
}
