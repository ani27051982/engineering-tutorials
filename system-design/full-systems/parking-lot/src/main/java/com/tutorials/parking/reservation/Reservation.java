package com.tutorials.parking.reservation;

import com.tutorials.parking.model.SpotType;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A booking for a spot type at a site from a start time. Row:
 * {@code reservations(reservation_id, site_id, spot_type, start_ts, state, spot_id, ticket_id)}.
 *
 * <pre>
 *   BOOKED --(start - hold lead)--> HOLDING --(entry with the code)--> CHECKED_IN
 *     |                                \--(start + grace passed)--> NO_SHOW (spot released, fee)
 *     \--cancel--> CANCELLED
 * </pre>
 *
 * @author Animesh Kumar Dubey
 */
public final class Reservation {

    /** Lifecycle. */
    public enum State {
        /** Booked; no spot set aside yet. */
        BOOKED,
        /** A spot is held (state HELD) for it. */
        HOLDING,
        /** The driver arrived and the spot became theirs. */
        CHECKED_IN,
        /** Nobody came in time; the spot went back to the pool. */
        NO_SHOW,
        /** Cancelled before the hold. */
        CANCELLED
    }

    private final String id;
    private final String siteId;
    private final SpotType type;
    private final long startMillis;
    private final AtomicReference<State> state = new AtomicReference<>(State.BOOKED);
    private volatile int spot = -1;
    private volatile String ticketId;

    /**
     * @param id          id
     * @param siteId      site
     * @param type        spot type
     * @param startMillis expected arrival
     */
    public Reservation(String id, String siteId, SpotType type, long startMillis) {
        this.id = id;
        this.siteId = siteId;
        this.type = type;
        this.startMillis = startMillis;
    }

    /**
     * @param from expected state
     * @param to   new state
     * @return true if this call moved it
     */
    public boolean move(State from, State to) {
        return state.compareAndSet(from, to);
    }

    /** @return id */
    public String id() {
        return id;
    }

    /** @return site */
    public String siteId() {
        return siteId;
    }

    /** @return type */
    public SpotType type() {
        return type;
    }

    /** @return start */
    public long startMillis() {
        return startMillis;
    }

    /** @return state */
    public State state() {
        return state.get();
    }

    /** @return held spot or -1 */
    public int spot() {
        return spot;
    }

    void spot(int s) {
        this.spot = s;
    }

    /** @return ticket it became, or null */
    public String ticketId() {
        return ticketId;
    }

    void ticketId(String t) {
        this.ticketId = t;
    }
}
