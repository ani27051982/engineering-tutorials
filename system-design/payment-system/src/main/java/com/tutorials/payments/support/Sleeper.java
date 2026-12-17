package com.tutorials.payments.support;

import java.time.Duration;

/**
 * Waits between retries. Production code sleeps the thread; tests pass
 * {@code clock::advance} so a back-off moves the {@link ManualClock} instead of the wall
 * clock, and a retry schedule of seconds runs in microseconds.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface Sleeper {

    /** Sleeps the current thread (restoring the interrupt flag if interrupted). */
    Sleeper THREAD = d -> {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    };

    /**
     * Waits for the given time.
     *
     * @param duration how long
     */
    void sleep(Duration duration);
}
