package com.tutorials.ridesharing.dispatch;

import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Driver status and reservations (example 3).
 *
 * <p>The index answers "who is near?", but the answer is stale the moment it is
 * returned: two riders searching at the same time see the same nearest driver. The
 * <em>reservation</em> is the step that decides, and it must be atomic:
 * {@link #tryReserve} changes {@code AVAILABLE -> RESERVED} only if the driver is still
 * available, in one synchronized step (a compare-and-set). The loser simply tries its
 * next candidate. In production this is a conditional write: {@code SET ... NX} in
 * Redis, or {@code UPDATE drivers SET trip = ? WHERE id = ? AND trip IS NULL}.
 *
 * <p>{@link #release} only frees a driver who holds <em>that</em> trip, so a late
 * "cancel" for an old trip cannot free a driver who has since been given a new one.
 *
 * @author Animesh Kumar Dubey
 */
public final class DriverRegistry {

    private record State(DriverStatus status, String tripId) {
    }

    private final Map<String, State> drivers = new HashMap<>();

    /**
     * Puts a driver online. A new or offline driver becomes available; a driver who is
     * reserved or on a trip keeps that status (a location update is not a status change).
     *
     * @param driverId the driver
     * @return the status after the call
     */
    public synchronized DriverStatus online(String driverId) {
        State s = drivers.get(driverId);
        if (s == null || s.status() == DriverStatus.OFFLINE) {
            drivers.put(driverId, new State(DriverStatus.AVAILABLE, null));
            return DriverStatus.AVAILABLE;
        }
        return s.status();
    }

    /**
     * Takes an available driver offline.
     *
     * @param driverId the driver
     * @throws IllegalStateException if the driver holds a trip (finish or cancel it first)
     */
    public synchronized void offline(String driverId) {
        State s = require(driverId);
        if (s.status() == DriverStatus.RESERVED || s.status() == DriverStatus.ON_TRIP) {
            throw new IllegalStateException(driverId + " holds trip " + s.tripId());
        }
        drivers.put(driverId, new State(DriverStatus.OFFLINE, null));
    }

    /**
     * Reserves an available driver for a trip, atomically.
     *
     * @param driverId the driver
     * @param tripId   the trip
     * @return true if this call got the driver; false if someone else did first
     */
    public synchronized boolean tryReserve(String driverId, String tripId) {
        State s = drivers.get(driverId);
        if (s == null || s.status() != DriverStatus.AVAILABLE) {
            return false;
        }
        drivers.put(driverId, new State(DriverStatus.RESERVED, tripId));
        return true;
    }

    /**
     * Marks the rider as picked up.
     *
     * @param driverId the driver
     * @param tripId   the trip the driver must hold
     * @throws IllegalStateException if the driver does not hold that trip
     */
    public synchronized void startTrip(String driverId, String tripId) {
        State s = require(driverId);
        if (s.status() != DriverStatus.RESERVED || !tripId.equals(s.tripId())) {
            throw new IllegalStateException(driverId + " is not reserved for " + tripId);
        }
        drivers.put(driverId, new State(DriverStatus.ON_TRIP, tripId));
    }

    /**
     * Frees a driver after a trip ends, is cancelled or is declined.
     *
     * @param driverId the driver
     * @param tripId   the trip being released
     * @return true if the driver held that trip and is now available
     */
    public synchronized boolean release(String driverId, String tripId) {
        State s = drivers.get(driverId);
        if (s == null || !tripId.equals(s.tripId())) {
            return false;
        }
        drivers.put(driverId, new State(DriverStatus.AVAILABLE, null));
        return true;
    }

    /**
     * @param driverId the driver
     * @return true if the driver may be offered a trip now
     */
    public synchronized boolean isAvailable(String driverId) {
        State s = drivers.get(driverId);
        return s != null && s.status() == DriverStatus.AVAILABLE;
    }

    /**
     * @param driverId the driver
     * @return its status
     * @throws NoSuchElementException if unknown
     */
    public synchronized DriverStatus status(String driverId) {
        return require(driverId).status();
    }

    /**
     * @param driverId the driver
     * @return the trip it holds, if any
     */
    public synchronized Optional<String> tripOf(String driverId) {
        return Optional.ofNullable(require(driverId).tripId());
    }

    /** @return every known driver and its status, sorted by id */
    public synchronized Map<String, DriverStatus> snapshot() {
        Map<String, DriverStatus> out = new TreeMap<>();
        drivers.forEach((id, s) -> out.put(id, s.status()));
        return out;
    }

    private State require(String driverId) {
        State s = drivers.get(driverId);
        if (s == null) {
            throw new NoSuchElementException("no driver " + driverId);
        }
        return s;
    }
}
