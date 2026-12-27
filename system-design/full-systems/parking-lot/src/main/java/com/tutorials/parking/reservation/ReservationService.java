package com.tutorials.parking.reservation;

import com.tutorials.parking.alloc.AllocationStrategy;
import com.tutorials.parking.core.Clock;
import com.tutorials.parking.core.FitRules;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotSlot;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reservations in advance, with a hold window and no-show release.
 *
 * <ul>
 *   <li><b>Quota.</b> At most {@code quota} of a type's spots may be reserved at once, so
 *       walk-in drivers are never locked out by bookings. Counting and booking happen under
 *       one lock per site.</li>
 *   <li><b>Protected capacity.</b> Bookings whose hold starts within the protection window
 *       count against walk-ins: a lot with 3 free EV bays and 3 bookings due in 20 minutes is
 *       full for walk-in EVs.</li>
 *   <li><b>Hold.</b> {@code holdLead} before the start a concrete spot is claimed with
 *       compare-and-set into state HELD; the driver's entry turns HELD into OCCUPIED.</li>
 *   <li><b>No-show.</b> {@code grace} after the start a hold that nobody used goes back to
 *       FREE. This lesson charges no fee for it.</li>
 * </ul>
 * One booking is touched by the background tick, a demo clock move and the driver's check-in, so
 * every change to it happens while holding its monitor: two holds at once would claim two bays
 * and remember only one.
 *
 * @author Animesh Kumar Dubey
 */
public final class ReservationService {

    private final Map<String, Garage> garages;
    private final AllocationStrategy strategy;
    private final Clock clock;
    private final double quota;
    private final long holdLeadMillis;
    private final long graceMillis;
    private final long protectWindowMillis;
    private final ConcurrentHashMap<String, Reservation> byId = new ConcurrentHashMap<>();
    private final Map<String, Object> siteLocks = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private final AtomicLong noShows = new AtomicLong();
    private final AtomicLong holdFailures = new AtomicLong();

    /**
     * @param garages             sites by id
     * @param strategy            which spot to hold
     * @param clock               clock
     * @param quota               share of a type's spots that may be reserved, e.g. 0.3
     * @param holdLeadMinutes     hold starts this long before the start
     * @param graceMinutes        no-show after start plus this
     * @param protectWindowMinutes bookings whose hold begins within this count against walk-ins
     */
    public ReservationService(Map<String, Garage> garages, AllocationStrategy strategy, Clock clock, double quota,
                              int holdLeadMinutes, int graceMinutes, int protectWindowMinutes) {
        this.garages = garages;
        this.strategy = strategy;
        this.clock = clock;
        this.quota = quota;
        this.holdLeadMillis = holdLeadMinutes * 60_000L;
        this.graceMillis = graceMinutes * 60_000L;
        this.protectWindowMillis = protectWindowMinutes * 60_000L;
    }

    /**
     * Books.
     *
     * @param siteId      site
     * @param type        spot type
     * @param startMillis expected arrival
     * @return the reservation (already holding a spot if the start is near)
     * @throws IllegalStateException with message {@code QUOTA} if the type's quota is used up, or
     *                               {@code FULL} if a spot is needed now and none is free
     */
    public Reservation reserve(String siteId, SpotType type, long startMillis) {
        Garage g = garage(siteId);
        synchronized (siteLock(siteId)) {
            return book(g, siteId, type, startMillis);
        }
    }

    /**
     * The lock that makes "count, then act" one step at a site: for the quota here, and for a
     * walk-in entry while bookings are protected.
     *
     * @param siteId site
     * @return its lock
     */
    public Object siteLock(String siteId) {
        return siteLocks.computeIfAbsent(siteId, s -> new Object());
    }

    private Reservation book(Garage g, String siteId, SpotType type, long startMillis) {
        int cap = g.layout().capacity(type);
        long active = byId.values().stream().filter(r -> r.siteId().equals(siteId) && r.type() == type
                && (r.state() == Reservation.State.BOOKED || r.state() == Reservation.State.HOLDING)).count();
        if (active + 1 > Math.floor(cap * quota)) {
            throw new IllegalStateException("QUOTA");
        }
        Reservation r = new Reservation(String.format("%s-R%05d", siteId, ids.incrementAndGet()), siteId, type,
                startMillis);
        if (clock.nowMillis() >= startMillis - holdLeadMillis && !hold(r)) {
            throw new IllegalStateException("FULL"); // better to refuse than to sell a spot that is not there
        }
        byId.put(r.id(), r);
        return r;
    }

    /**
     * Moves bookings into their hold and releases no-shows. Called every few seconds.
     *
     * @return reservations released as no-shows by this call
     */
    public List<Reservation> tick() {
        long now = clock.nowMillis();
        List<Reservation> released = new ArrayList<>();
        for (Reservation r : byId.values()) {
            synchronized (r) {
                if (r.state() == Reservation.State.BOOKED && now >= r.startMillis() - holdLeadMillis) {
                    hold(r);
                }
                if ((r.state() == Reservation.State.HOLDING || r.state() == Reservation.State.BOOKED)
                        && now > r.startMillis() + graceMillis) {
                    r.move(r.state(), Reservation.State.NO_SHOW);
                    if (r.spot() >= 0) {
                        garage(r.siteId()).release(r.spot(), r.id());
                    }
                    noShows.incrementAndGet();
                    released.add(r);
                }
            }
        }
        return released;
    }

    /** Claims a spot for a booking that has none. The caller holds the booking's monitor (or has not shared it yet). */
    private boolean hold(Reservation r) {
        Garage g = garage(r.siteId());
        for (int round = 0; round < 4; round++) {
            for (int c : strategy.candidatesOfType(g, r.type(), 4, r.id().hashCode() + round)) {
                SpotSlot s = g.slot(c);
                if (s.state() == SpotState.FREE && g.compareAndSet(c, s, SpotState.HELD, r.id())) {
                    r.spot(c);
                    r.move(Reservation.State.BOOKED, Reservation.State.HOLDING);
                    return true;
                }
            }
        }
        holdFailures.incrementAndGet();
        return false;
    }

    /**
     * The driver arrives with the reservation code.
     *
     * @param reservationId reservation
     * @param siteId        the site the driver is at
     * @param v             the vehicle at the gate
     * @param ticketId      the ticket being issued
     * @return the spot index now OCCUPIED by the ticket
     * @throws IllegalStateException with the reason ({@code UNKNOWN_RESERVATION}, {@code WRONG_SITE},
     *                               {@code WRONG_VEHICLE}, {@code ALREADY_USED}, {@code EXPIRED},
     *                               {@code NO_SPOT})
     */
    public int checkIn(String reservationId, String siteId, Vehicle v, String ticketId) {
        Reservation r = byId.get(reservationId);
        if (r == null) {
            throw new IllegalStateException("UNKNOWN_RESERVATION");
        }
        if (!r.siteId().equals(siteId)) {
            throw new IllegalStateException("WRONG_SITE"); // spot numbers mean something else there
        }
        if (!FitRules.fits(v, r.type())) {
            throw new IllegalStateException("WRONG_VEHICLE");
        }
        synchronized (r) {
            return checkIn(r, ticketId);
        }
    }

    private int checkIn(Reservation r, String ticketId) {
        if (r.state() == Reservation.State.BOOKED && !hold(r)) { // early arrival, or no spot was free before
            throw new IllegalStateException("NO_SPOT");
        }
        if (r.state() != Reservation.State.HOLDING) {
            throw new IllegalStateException(r.state() == Reservation.State.CHECKED_IN ? "ALREADY_USED" : "EXPIRED");
        }
        Garage g = garage(r.siteId());
        SpotSlot s = g.slot(r.spot());
        if (s.state() != SpotState.HELD || !r.id().equals(s.holder())
                || !g.compareAndSet(r.spot(), s, SpotState.OCCUPIED, ticketId)) {
            throw new IllegalStateException("NO_SPOT");
        }
        r.move(Reservation.State.HOLDING, Reservation.State.CHECKED_IN);
        r.ticketId(ticketId);
        return r.spot();
    }

    /**
     * Bookings that will need a spot soon, which walk-ins must leave alone.
     *
     * @param siteId site
     * @param type   type
     * @return bookings of that type not yet holding whose hold starts within the window
     */
    public int protectedCount(String siteId, SpotType type) {
        long now = clock.nowMillis();
        int n = 0;
        for (Reservation r : byId.values()) {
            if (r.siteId().equals(siteId) && r.type() == type && r.state() == Reservation.State.BOOKED
                    && r.startMillis() - holdLeadMillis <= now + protectWindowMillis) {
                n++;
            }
        }
        return n;
    }

    /**
     * @param siteId site
     * @return whether any type at the site has bookings that walk-ins must leave a spot for
     */
    public boolean protecting(String siteId) {
        for (SpotType t : SpotType.values()) {
            if (protectedCount(siteId, t) > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param id id
     * @return the reservation or null
     */
    public Reservation get(String id) {
        return byId.get(id);
    }

    /** @return no-shows released so far */
    public long noShows() {
        return noShows.get();
    }

    /** @return holds that found no free spot (the lot filled before the hold window) */
    public long holdFailures() {
        return holdFailures.get();
    }

    private Garage garage(String siteId) {
        Garage g = garages.get(siteId);
        if (g == null) {
            throw new java.util.NoSuchElementException("unknown site " + siteId);
        }
        return g;
    }
}
