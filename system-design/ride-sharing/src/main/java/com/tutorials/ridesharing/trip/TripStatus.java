package com.tutorials.ridesharing.trip;

/**
 * The states of a trip (example 4). {@link #COMPLETED} and {@link #CANCELLED}
 * are final.
 *
 * @author Animesh Kumar Dubey
 */
public enum TripStatus {
    /** The rider asked; no driver holds the trip yet. */
    REQUESTED,
    /** A driver is reserved and driving to the pickup. */
    MATCHED,
    /** The driver is at the pickup, waiting for the rider. */
    ARRIVED,
    /** The rider is in the car. */
    IN_PROGRESS,
    /** Dropped off; the fare is due. */
    COMPLETED,
    /** Ended without a ride: rider or driver cancelled, or no driver was found. */
    CANCELLED;

    /** @return true for a state no transition leaves */
    public boolean isFinal() {
        return this == COMPLETED || this == CANCELLED;
    }
}
