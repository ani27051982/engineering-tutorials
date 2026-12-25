package com.tutorials.controlplane.support;

/**
 * The time in milliseconds since 1970. Injected everywhere, so that tests, examples and the
 * simulation run on a {@link VirtualClock} and never wait.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface TimeSource {

    /** @return the time now, in milliseconds */
    long nowMs();

    /** @return the clock of this machine */
    static TimeSource system() {
        return System::currentTimeMillis;
    }
}
