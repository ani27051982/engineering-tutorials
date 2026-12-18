package com.tutorials.architectures.support;

/**
 * Where every component reads the time, in <b>microseconds</b>. An in-process call costs
 * microseconds and a network hop a fraction of a millisecond, so milliseconds are too
 * coarse. Production uses a monotonic system clock; tests, the worked examples and the
 * load simulation use a {@link VirtualClock} that moves only when they say so, which is
 * what makes registry heartbeats, timeouts and the traffic spike deterministic.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface TimeSource {

    /** @return the current time in microseconds */
    long micros();

    /** @return a monotonic wall clock (System.nanoTime based) */
    static TimeSource system() {
        long origin = System.nanoTime();
        return () -> (System.nanoTime() - origin) / 1_000 + 1_000_000;
    }
}
