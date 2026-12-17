package com.tutorials.outbox.support;

/**
 * Where every component reads the time, in milliseconds. Production uses the system
 * clock; tests, the worked examples and the load simulation use a {@link VirtualClock}
 * that moves only when they say so, which is what makes leases, back-offs and publish
 * lag deterministic.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface TimeSource {

    /** @return the current time in milliseconds */
    long millis();

    /** @return the wall clock */
    static TimeSource system() {
        return System::currentTimeMillis;
    }
}
