package com.tutorials.ridesharing.outbox;

import com.tutorials.ridesharing.trip.TripStatus;

/**
 * One trip state change as the driver app or dispatch sends it.
 *
 * <p>The sender chooses {@code eventId} once and reuses it on every retry, which is what lets
 * the receiver recognise a retry (a double tap, a timed-out request sent again, a message
 * queue redelivering after a crash) and apply it only once.
 *
 * @param eventId   unique per state change, stable across retries
 * @param tripId    the trip
 * @param to        the state the trip moves to
 * @param driverId  the driver (for MATCHED), else may be null
 * @param fareCents the fare to charge (for COMPLETED), else 0
 *
 * @author Animesh Kumar Dubey
 */
public record TripEvent(String eventId, String tripId, TripStatus to, String driverId, long fareCents) {

    /** Validates. */
    public TripEvent {
        if (eventId == null || eventId.isBlank() || tripId == null || tripId.isBlank() || to == null) {
            throw new IllegalArgumentException("eventId, tripId and to are required");
        }
        if (fareCents < 0) {
            throw new IllegalArgumentException("fareCents must be >= 0");
        }
    }
}
