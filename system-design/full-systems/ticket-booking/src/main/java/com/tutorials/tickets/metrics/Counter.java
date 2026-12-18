// Author: Animesh Kumar Dubey
package com.tutorials.tickets.metrics;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A monotonically increasing count (Prometheus type {@code counter}).
 *
 * @author Animesh Kumar Dubey
 */
public final class Counter {

    private final AtomicLong value = new AtomicLong();

    /** Adds one. */
    public void inc() {
        value.incrementAndGet();
    }

    /**
     * Adds a non-negative amount.
     *
     * @param n how much
     */
    public void add(long n) {
        if (n < 0) {
            throw new IllegalArgumentException("a counter only goes up");
        }
        value.addAndGet(n);
    }

    /** @return the current count */
    public long value() {
        return value.get();
    }
}
