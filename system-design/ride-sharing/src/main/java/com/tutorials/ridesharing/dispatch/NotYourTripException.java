package com.tutorials.ridesharing.dispatch;

/**
 * A driver tried to act on a trip that is assigned to someone else (or to no
 * one).
 *
 * @author Animesh Kumar Dubey
 */
public final class NotYourTripException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param tripId   the trip
     * @param driverId the driver who tried
     */
    public NotYourTripException(String tripId, String driverId) {
        super(driverId + " is not the driver of " + tripId);
    }
}
