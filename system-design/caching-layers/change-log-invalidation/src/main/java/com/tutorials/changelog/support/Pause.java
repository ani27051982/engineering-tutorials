package com.tutorials.changelog.support;

import java.util.concurrent.locks.LockSupport;

/**
 * How a request waits for a modelled round trip: the service really parks its thread, tests and
 * examples move a virtual clock instead.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface Pause {

    /**
     * Waits.
     *
     * @param micros how long
     */
    void micros(long micros);

    /** @return a pause that parks the calling thread */
    static Pause real() {
        return micros -> LockSupport.parkNanos(micros * 1_000);
    }
}
