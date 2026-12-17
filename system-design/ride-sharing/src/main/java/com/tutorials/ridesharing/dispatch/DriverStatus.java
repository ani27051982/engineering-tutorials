package com.tutorials.ridesharing.dispatch;

/**
 * What a driver is doing, as far as dispatch is concerned (example 3).
 *
 * @author Animesh Kumar Dubey
 */
public enum DriverStatus {
    /** Online and free: may be offered a trip. */
    AVAILABLE,
    /** Holding one trip: driving to the pickup or waiting there. Cannot be offered another. */
    RESERVED,
    /** The rider is in the car. */
    ON_TRIP,
    /** Not taking trips; still known to the registry. */
    OFFLINE
}
