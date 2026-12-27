package com.tutorials.parking.ticket;

import com.tutorials.parking.model.Vehicle;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * One visit: who, where, since when, at which surge multiplier, and the lifecycle state. The
 * row in the data model is
 * {@code tickets(ticket_id, site_id, plate, vehicle, spot_id, entry_ts, entry_gate,
 * surge_multiplier, reservation_id, state, paid_minor, paid_kwh, payments, version)}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Ticket {

    private final String id;
    private final String siteId;
    private final Vehicle vehicle;
    private volatile int spot;
    private final long entryMillis;
    private final String entryGate;
    private final double surge;
    private final String reservationId;
    private final AtomicReference<TicketState> state = new AtomicReference<>(new TicketState.Issued());
    private final AtomicLong paidMinor = new AtomicLong();
    private final AtomicInteger payments = new AtomicInteger();
    private final AtomicInteger closedIntents = new AtomicInteger();
    private volatile double paidKWh;

    /**
     * @param id            ticket id
     * @param siteId        site
     * @param vehicle       vehicle
     * @param spot          spot index, or -1 for a ticket issued offline without a spot
     * @param entryMillis   entry time
     * @param entryGate     entry gate
     * @param surge         surge multiplier locked at entry
     * @param reservationId reservation it checked in, or null
     */
    public Ticket(String id, String siteId, Vehicle vehicle, int spot, long entryMillis, String entryGate, double surge,
                  String reservationId) {
        this.id = id;
        this.siteId = siteId;
        this.vehicle = vehicle;
        this.spot = spot;
        this.entryMillis = entryMillis;
        this.entryGate = entryGate;
        this.surge = surge;
        this.reservationId = reservationId;
    }

    /**
     * What a transition did.
     *
     * @param before state before
     * @param after  state after
     */
    public record Transition(TicketState before, TicketState after) {
    }

    /**
     * Applies an event atomically: computes the next state from the current one and swaps it
     * in with compare-and-set, retrying if another thread changed it in between. Exactly one of
     * two racing exits wins; the other sees {@code EXITED} and is refused.
     *
     * @param event the event, as a function of the current state (may throw
     *              {@link IllegalTransitionException})
     * @return before and after
     */
    public Transition apply(UnaryOperator<TicketState> event) {
        while (true) {
            TicketState cur = state.get();
            TicketState next = event.apply(cur);
            if (next == cur || state.compareAndSet(cur, next)) {
                return new Transition(cur, next);
            }
        }
    }

    /**
     * The naive alternative used only by the bug example: overwrite the state without checking
     * that it is still what was read.
     *
     * @param next new state
     */
    public void forceState(TicketState next) {
        state.set(next);
    }

    /**
     * Records a confirmed payment.
     *
     * @param amountMinor amount
     * @return payments recorded so far
     */
    public int recordPayment(long amountMinor) {
        return recordPayment(amountMinor, 0);
    }

    /**
     * Records a confirmed payment that included charging energy. The energy is kept: a later
     * quote that leaves it out would count the money paid for it as money paid for parking.
     *
     * @param amountMinor amount
     * @param kWh         energy up to now, all of it (a meter reading, not a difference)
     * @return payments recorded so far
     */
    public synchronized int recordPayment(long amountMinor, double kWh) {
        paidKWh = Math.max(paidKWh, kWh);
        paidMinor.addAndGet(amountMinor);
        closedIntents.incrementAndGet();
        return payments.incrementAndGet();
    }

    /**
     * Records a declined payment: its intent is closed, so the next attempt (another card)
     * gets a new intent key instead of the provider's stored decline.
     */
    public void recordDecline() {
        closedIntents.incrementAndGet();
    }

    /** @return current state */
    public TicketState state() {
        return state.get();
    }

    /** @return ticket id */
    public String id() {
        return id;
    }

    /** @return site */
    public String siteId() {
        return siteId;
    }

    /** @return vehicle */
    public Vehicle vehicle() {
        return vehicle;
    }

    /** @return spot index or -1 */
    public int spot() {
        return spot;
    }

    /**
     * Records that the car is in another spot than the one first assigned (reconciliation of a
     * ticket issued twice, or a floating offline ticket bound to a spot).
     *
     * @param newSpot spot index
     */
    public void moveTo(int newSpot) {
        this.spot = newSpot;
    }

    /** @return entry time */
    public long entryMillis() {
        return entryMillis;
    }

    /** @return entry gate */
    public String entryGate() {
        return entryGate;
    }

    /** @return surge multiplier locked at entry */
    public double surge() {
        return surge;
    }

    /** @return reservation id or null */
    public String reservationId() {
        return reservationId;
    }

    /** @return total paid so far */
    public long paidMinor() {
        return paidMinor.get();
    }

    /** @return charging energy already paid for (the highest meter reading of a payment) */
    public double paidKWh() {
        return paidKWh;
    }

    /** @return number of confirmed payments (the next payment's sequence number) */
    public int payments() {
        return payments.get();
    }

    /**
     * @return the provider idempotency key of the next payment intent: ticket and intent
     *         number. An intent closes when it is charged or declined; a timeout leaves it open,
     *         so every retry of an unknown outcome reuses the same key.
     */
    public String nextIntentKey() {
        return id + ":pay-" + (closedIntents.get() + 1);
    }
}
