package com.tutorials.ridesharing.trip;

import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.pricing.FareQuote;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * One trip and its history (example 4). Mutated only through {@link #moveTo}, which
 * applies the {@link TripStateMachine}; all methods are synchronized on the trip, so two
 * requests for the same trip (a double-tapped "start") are serialised.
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

    synchronized void assign(String driver, long distanceMetres, long eta) {
        this.driverId = driver;
        this.driverDistanceMetres = distanceMetres;
        this.etaSeconds = eta;
    }

    /**
     * Records the driver (called by the dispatcher together with {@code moveTo(MATCHED)}).
     *
     * @param driver         driver id, or null to clear after a decline
     * @param distanceMetres driver's straight-line distance to the pickup
     * @param eta            estimated seconds to the pickup
     */
    public synchronized void setDriver(String driver, long distanceMetres, long eta) {
        assign(driver, distanceMetres, eta);
    }

    /**
     * Remembers a driver who declined, so the next search skips them.
     *
     * @param driver driver id
     */
    public synchronized void addDecline(String driver) {
        declinedBy.add(driver);
    }

    /** @param reason why the trip was cancelled */
    public synchronized void setCancelReason(String reason) {
        this.cancelReason = reason;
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
