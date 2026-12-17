package com.tutorials.ridesharing.dispatch;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Exactly-once assignment of a driver: an offer is a lease, taken with a conditional update.
 *
 * <p>Dispatch searches a <em>replica</em> of driver availability (the location index, a
 * cache, another region's copy), and that replica is always a little stale. Two dispatch
 * workers can therefore pick the same "free" driver for two riders. The step that decides
 * must be a conditional write on the one authoritative record:
 * <pre>
 *   UPDATE drivers SET trip = :trip, token = :next, offer_expires = :t
 *    WHERE id = :driver AND (trip IS NULL OR (state = 'OFFERED' AND offer_expires &lt;= now()))
 * </pre>
 * (or {@code SET driver:d1 trip-7 NX PX 10000} in Redis). Here {@link #tryOffer} does that
 * with {@link ConcurrentHashMap#compute}, which runs atomically per key.
 *
 * <p>An offer is a <b>lease</b>: it expires after the accept timeout unless the driver
 * accepts, so a driver whose phone never shows the offer is freed for someone else without
 * anyone having to remember to release it. Every lease carries a <b>fencing token</b>
 * (a counter that only goes up): {@link #confirm} and {@link #release} name the token they
 * hold, so a late "accept" for an offer that already timed out and went to another trip is
 * refused instead of stealing the driver back.
 *
 * <p>The constructor's {@code conditional = false} turns the write into a blind overwrite
 * (check on the stale replica, then {@code SET} without a condition). The load test uses it
 * to show the anomaly the condition prevents: one driver assigned to two trips.
 *
 * @author Animesh Kumar Dubey
 */
public final class DriverLeases {

    /** Lease state. */
    public enum State {
        /** Offered to the driver, waiting for an answer until it expires. */
        OFFERED,
        /** The driver accepted: held until the trip ends or is cancelled. */
        ASSIGNED
    }

    /**
     * A driver's lease.
     *
     * @param driverId  the driver
     * @param tripId    the trip it is offered or assigned to
     * @param token     fencing token, unique and increasing
     * @param state     offered or assigned
     * @param expiresAt when an offer lapses ({@code Instant.MAX} once assigned)
     */
    public record Lease(String driverId, String tripId, long token, State state, Instant expiresAt) {
    }

    private final boolean conditional;
    private final ConcurrentHashMap<String, Lease> leases = new ConcurrentHashMap<>();
    private final AtomicLong tokens = new AtomicLong();
    private final LongAdder conflicts = new LongAdder();
    private final LongAdder lateAccepts = new LongAdder();

    /** A table with conditional writes (the safe default). */
    public DriverLeases() {
        this(true);
    }

    /**
     * @param conditional false to overwrite blindly (only to demonstrate double assignment)
     */
    public DriverLeases(boolean conditional) {
        this.conditional = conditional;
    }

    /**
     * Offers a driver to a trip if nobody holds it (or the holder's offer lapsed).
     *
     * @param driverId the driver
     * @param tripId   the trip
     * @param now      the current time
     * @param timeout  how long the driver has to accept
     * @return the new lease, or empty if another trip holds the driver
     */
    public Optional<Lease> tryOffer(String driverId, String tripId, Instant now, Duration timeout) {
        Lease[] granted = {null};
        leases.compute(driverId, (id, cur) -> {
            if (conditional && cur != null && !lapsed(cur, now)) {
                return cur;
            }
            granted[0] = new Lease(id, tripId, tokens.incrementAndGet(), State.OFFERED, now.plus(timeout));
            return granted[0];
        });
        if (granted[0] == null) {
            conflicts.increment();
        }
        return Optional.ofNullable(granted[0]);
    }

    /**
     * The driver accepts: turns the offer into an assignment if the lease is still the
     * caller's and has not lapsed.
     *
     * <p>Without conditional writes the accept is applied blindly: the driver is assigned
     * to {@code tripId} whatever the table says, which is how one driver ends up on two
     * trips when two offers went out from a stale view.
     *
     * @param driverId the driver
     * @param tripId   the trip being accepted
     * @param token    the token of the offer being accepted
     * @param now      the current time
     * @return the assigned lease, or empty if the offer lapsed or was given away
     */
    public Optional<Lease> confirm(String driverId, String tripId, long token, Instant now) {
        Lease[] done = {null};
        leases.compute(driverId, (id, cur) -> {
            boolean mine = cur != null && cur.token() == token && cur.tripId().equals(tripId)
                    && cur.state() == State.OFFERED && cur.expiresAt().isAfter(now);
            if (mine || !conditional) {
                done[0] = new Lease(id, tripId, token, State.ASSIGNED, Instant.MAX);
                return done[0];
            }
            return cur;
        });
        if (done[0] == null) {
            lateAccepts.increment();
        }
        return Optional.ofNullable(done[0]);
    }

    /**
     * Frees a driver: only the holder of the current token can (decline, trip end, cancel).
     *
     * @param driverId the driver
     * @param token    the caller's token
     * @return true if the lease was the caller's and is gone
     */
    public boolean release(String driverId, long token) {
        boolean[] removed = {false};
        leases.computeIfPresent(driverId, (id, cur) -> {
            if (cur.token() == token) {
                removed[0] = true;
                return null;
            }
            return cur;
        });
        return removed[0];
    }

    /**
     * @param driverId the driver
     * @param now      the current time
     * @return true if no live lease holds the driver
     */
    public boolean isFree(String driverId, Instant now) {
        Lease l = leases.get(driverId);
        return l == null || lapsed(l, now);
    }

    /**
     * @param driverId the driver
     * @return its lease, lapsed or not
     */
    public Optional<Lease> lease(String driverId) {
        return Optional.ofNullable(leases.get(driverId));
    }

    /** @return offers refused because another trip held the driver (double assignments prevented) */
    public long conflicts() {
        return conflicts.sum();
    }

    /** @return accepts refused because the offer had lapsed or was given away */
    public long lateAccepts() {
        return lateAccepts.sum();
    }

    /** @return every lease by driver, sorted */
    public Map<String, Lease> snapshot() {
        return new TreeMap<>(leases);
    }

    /** @return true if writes are conditional */
    public boolean conditional() {
        return conditional;
    }

    private static boolean lapsed(Lease l, Instant now) {
        return l.state() == State.OFFERED && !l.expiresAt().isAfter(now);
    }
}
