package com.tutorials.ridesharing.trip;

/**
 * A trip was asked to move to a state that its current state does not lead to.
 *
 * @author Animesh Kumar Dubey
 */
public final class IllegalTransitionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final TripStatus from;
    private final TripStatus to;

    /**
     * Creates the exception.
     *
     * @param tripId the trip
     * @param from   its current state
     * @param to     the requested state
     */
    public IllegalTransitionException(String tripId, TripStatus from, TripStatus to) {
        super(tripId + " cannot go from " + from + " to " + to);
        this.from = from;
        this.to = to;
    }

    /** @return the current state */
    public TripStatus from() {
        return from;
    }

    /** @return the requested state */
    public TripStatus to() {
        return to;
    }
}
