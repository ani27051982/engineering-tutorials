package com.tutorials.ridesharing.trip;

import com.tutorials.ridesharing.dispatch.NotYourTripException;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.pricing.FareQuote;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * One trip and its history (example 4). Every change goes through {@link #moveTo}, which
 * applies the {@link TripStateMachine}; all methods are synchronized on the trip, so two
 * requests for the same trip (a double-tapped "start") are serialised.
 *
 * <p>A change that needs a check and several fields ({@link #match}, {@link #decline},
 * {@link #cancel}) is one method, not a series of setters: between two calls another request
 * could change the trip, and the second call would then overwrite the other one's driver.
 *
 * @author Animesh Kumar Dubey
 */
public final class Trip {

    /**
     * One entry of the history.
     *
     * @param status the state entered
     * @param at     when
     * @param note   why (driver id, cancel reason, ...)
     */
    public record Transition(TripStatus status, Instant at, String note) {
    }

    private final String id;
    private final String riderId;
    private final GeoPoint pickup;
    private final GeoPoint dropoff;
    private final FareQuote quote;
    private final List<Transition> history = new ArrayList<>();
    private final Set<String> declinedBy = new TreeSet<>();
    private TripStatus status;
    private String driverId;
    private long driverDistanceMetres;
    private long etaSeconds;
    private String cancelReason;

    /**
     * Creates a trip in {@link TripStatus#REQUESTED}.
     *
     * @param id      trip id
     * @param riderId the rider
     * @param pickup  where to pick up
     * @param dropoff where to go
     * @param quote   the upfront price shown to the rider
     * @param at      request time
     */
    public Trip(String id, String riderId, GeoPoint pickup, GeoPoint dropoff, FareQuote quote, Instant at) {
        this.id = id;
        this.riderId = riderId;
        this.pickup = pickup;
        this.dropoff = dropoff;
        this.quote = quote;
        this.status = TripStatus.REQUESTED;
        history.add(new Transition(TripStatus.REQUESTED, at, riderId));
    }

    /**
     * Moves to another state if the table allows it.
     *
     * @param next the state to enter
     * @param at   when
     * @param note why
     * @throws IllegalTransitionException if not allowed
     */
    public synchronized void moveTo(TripStatus next, Instant at, String note) {
        if (!TripStateMachine.canMove(status, next)) {
            throw new IllegalTransitionException(id, status, next);
        }
        status = next;
        history.add(new Transition(next, at, note));
    }

    /**
     * Records the driver and moves to {@code MATCHED}, in one step. Of two dispatchers that
     * each reserved a driver for this trip only the first succeeds; the other one gets the
     * exception, changes nothing here and must release the driver it reserved.
     *
     * @param driver         driver id
     * @param distanceMetres driver's straight-line distance to the pickup
     * @param eta            estimated seconds to the pickup
     * @param at             when
     * @throws IllegalTransitionException if the trip is no longer waiting for a driver
     */
    public synchronized void match(String driver, long distanceMetres, long eta, Instant at) {
        moveTo(TripStatus.MATCHED, at, driver); // throws before any field below changes
        driverId = driver;
        driverDistanceMetres = distanceMetres;
        etaSeconds = eta;
    }

    /**
     * A move that only the trip's driver may make (arrive, start, complete).
     *
     * @param next   the state to enter
     * @param driver the driver asking
     * @param at     when
     * @throws NotYourTripException       if the trip has another driver, or none
     * @throws IllegalTransitionException if not allowed
     */
    public synchronized void moveByDriver(TripStatus next, String driver, Instant at) {
        requireDriver(driver);
        moveTo(next, at, driver);
    }

    /**
     * The driver declines: back to {@code REQUESTED} without a driver, and the next search
     * skips this one. A second copy of the same decline is refused, because by then the trip
     * has no driver or another one.
     *
     * @param driver the driver declining
     * @param at     when
     * @throws NotYourTripException       if the trip has another driver, or none
     * @throws IllegalTransitionException if the driver has already arrived
     */
    public synchronized void decline(String driver, Instant at) {
        requireDriver(driver);
        moveTo(TripStatus.REQUESTED, at, "declined by " + driver);
        declinedBy.add(driver);
        driverId = null;
        driverDistanceMetres = 0;
        etaSeconds = 0;
    }

    /**
     * Cancels the trip.
     *
     * @param at     when
     * @param reason why
     * @return the driver to release, or null if it had none
     * @throws IllegalTransitionException if the ride has started or the trip has ended
     */
    public synchronized String cancel(Instant at, String reason) {
        moveTo(TripStatus.CANCELLED, at, reason);
        cancelReason = reason;
        return driverId;
    }

    /**
     * Ends a trip that is still looking for a driver.
     *
     * @param at     when
     * @param reason why
     * @return true if the trip is over now (or was already), false if a driver holds it
     */
    public synchronized boolean endIfWaiting(Instant at, String reason) {
        if (status == TripStatus.REQUESTED) {
            cancel(at, reason);
        }
        return status == TripStatus.CANCELLED || status == TripStatus.COMPLETED;
    }

    private void requireDriver(String driver) {
        if (driver == null || !driver.equals(driverId)) {
            throw new NotYourTripException(id, driver);
        }
    }

    /** @return trip id */
    public String id() {
        return id;
    }

    /** @return rider id */
    public String riderId() {
        return riderId;
    }

    /** @return pickup point */
    public GeoPoint pickup() {
        return pickup;
    }

    /** @return dropoff point */
    public GeoPoint dropoff() {
        return dropoff;
    }

    /** @return the upfront fare quote */
    public FareQuote quote() {
        return quote;
    }

    /** @return current state */
    public synchronized TripStatus status() {
        return status;
    }

    /** @return assigned driver, or null */
    public synchronized String driverId() {
        return driverId;
    }

    /** @return the assigned driver's distance to the pickup when matched */
    public synchronized long driverDistanceMetres() {
        return driverDistanceMetres;
    }

    /** @return estimated seconds until the driver reaches the pickup */
    public synchronized long etaSeconds() {
        return etaSeconds;
    }

    /** @return drivers who declined this trip */
    public synchronized Set<String> declinedBy() {
        return Set.copyOf(declinedBy);
    }

    /** @return why it was cancelled, or null */
    public synchronized String cancelReason() {
        return cancelReason;
    }

    /** @return every state entered, oldest first */
    public synchronized List<Transition> history() {
        return Collections.unmodifiableList(new ArrayList<>(history));
    }
}
