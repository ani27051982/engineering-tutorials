package com.tutorials.messagequeue.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * A {@link Clock} that moves only when told to, optionally by a fixed step on
 * every reading.
 *
 * <p>Injecting a clock instead of calling {@code Instant.now()} makes every time-based
 * decision (timeouts, expiry, retention) reproducible, which the golden-file tests depend on.
 *
 * @author Animesh Kumar Dubey
 */
public final class ManualClock extends Clock {

    private Instant now;
    private final Duration autoAdvance;

    /**
     * Creates a clock that only moves on {@link #advance}.
     *
     * @param start the initial instant
     */
    public ManualClock(Instant start) {
        this(start, Duration.ZERO);
    }

    /**
     * Creates a clock that also moves forward by {@code autoAdvance} after every reading.
     *
     * @param start       the initial instant
     * @param autoAdvance added after each {@link #instant()} call
     */
    public ManualClock(Instant start, Duration autoAdvance) {
        this.now = start;
        this.autoAdvance = autoAdvance;
    }

    /**
     * Moves the clock forward.
     *
     * @param duration how far
     */
    public synchronized void advance(Duration duration) {
        if (duration.isNegative()) {
            throw new IllegalArgumentException("time does not go backwards");
        }
        now = now.plus(duration);
    }

    @Override
    public synchronized Instant instant() {
        Instant current = now;
        now = now.plus(autoAdvance);
        return current;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException("ManualClock is always UTC");
    }
}
