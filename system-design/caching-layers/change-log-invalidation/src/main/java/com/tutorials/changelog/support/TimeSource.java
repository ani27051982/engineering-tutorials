package com.tutorials.changelog.support;

/**
 * Where every component reads the time, in <b>microseconds</b>. The service uses a monotonic
 * system clock; tests, worked examples and the simulation use a {@link VirtualClock}, which
 * makes log lag, flush delays, TTLs and races repeatable.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface TimeSource {

    /** @return the current time in microseconds */
    long micros();

    /** @return a monotonic clock that starts near 1 s, so a time of 0 always means "never" */
    static TimeSource system() {
        long origin = System.nanoTime();
        return () -> (System.nanoTime() - origin) / 1_000 + 1_000_000;
    }
}
