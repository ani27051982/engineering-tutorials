package com.tutorials.parking.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * The system clock plus an offset that an operator can move forward
 * ({@code POST /admin/clock}), so that the demo server can show what a three-hour stay costs
 * without waiting three hours.
 *
 * @author Animesh Kumar Dubey
 */
public final class OffsetClock implements Clock {

    private final AtomicLong offsetMillis = new AtomicLong();

    @Override
    public long nowMillis() {
        return System.currentTimeMillis() + offsetMillis.get();
    }

    /**
     * Moves the clock forward.
     *
     * @param seconds seconds, at least 0
     */
    public void advanceSeconds(long seconds) {
        if (seconds < 0) {
            throw new IllegalArgumentException("the clock only moves forward");
        }
        offsetMillis.addAndGet(seconds * 1000);
    }

    /** @return how far ahead of the system clock this clock runs, in seconds */
    public long offsetSeconds() {
        return offsetMillis.get() / 1000;
    }
}
