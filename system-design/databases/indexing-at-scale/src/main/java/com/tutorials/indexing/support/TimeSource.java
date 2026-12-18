package com.tutorials.indexing.support;

/**
 * Where "now" comes from: the wall clock in the HTTP service, a virtual clock in tests and in
 * the simulation, so every timing (async index lag, build progress) is reproducible.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface TimeSource {

    /** @return the current time in microseconds */
    long nowMicros();

    /** @return the system clock (monotonic, microseconds) */
    static TimeSource system() {
        long origin = System.nanoTime();
        return () -> (System.nanoTime() - origin) / 1_000;
    }
}
