package com.tutorials.parking.core;

/**
 * Wall time as the parking system sees it. Everything that prices, expires or timestamps
 * reads this interface, never {@code System.currentTimeMillis()}, so that the examples and
 * the load test can run a whole morning on a virtual clock in milliseconds of real time.
 *
 * @author Animesh Kumar Dubey
 */
public interface Clock {

    /** @return milliseconds since the Unix epoch */
    long nowMillis();
}
