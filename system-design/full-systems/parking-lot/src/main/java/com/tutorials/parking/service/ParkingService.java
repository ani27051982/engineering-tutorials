package com.tutorials.parking.service;

import com.tutorials.parking.alloc.AllocationStrategy;
import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.alloc.Allocator;
import com.tutorials.parking.core.Clock;
import com.tutorials.parking.core.FitRules;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.events.DisplayBoard;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.metrics.Metrics;
import com.tutorials.parking.metrics.RateWindow;
import com.tutorials.parking.model.SpotInfo;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.payment.FakeProvider;
import com.tutorials.parking.payment.IdempotencyStore;
import com.tutorials.parking.payment.PaymentOutcome;
import com.tutorials.parking.payment.PaymentService;
import com.tutorials.parking.pricing.PricingEngine;
import com.tutorials.parking.pricing.Quote;
import com.tutorials.parking.pricing.QuoteLine;
import com.tutorials.parking.reservation.Reservation;
import com.tutorials.parking.reservation.ReservationService;
import com.tutorials.parking.ticket.IllegalTransitionException;
import com.tutorials.parking.ticket.PaidToken;
import com.tutorials.parking.ticket.Ticket;
import com.tutorials.parking.ticket.TicketState;
import com.tutorials.parking.ticket.TicketStore;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The site service: entries, exits, pay stations, lost tickets, quotes, reservations and gate
 * leases for all the sites of one partition. In production each partition (a group of sites)
 * runs its own copy with its own database; everything a gate does at a site touches only that
 * site's rows, so a site never needs a cross-partition transaction.
 *
 * <p>Entry: idempotency check, one active ticket per plate, protected capacity for bookings,
 * allocation (strategy plus a safe allocator), surge locked at entry. Exit: idempotency
 * check, quote, at most one payment in flight per ticket (state machine), a provider key per
 * payment intent, exit by compare-and-set, release by the holder only.
 *
 * @author Animesh Kumar Dubey
 */
public final class ParkingService {

    private final ServiceConfig cfg;
    private final Clock clock;
    private final Map<String, Garage> garages = new LinkedHashMap<>();
    private final Map<String, List<DisplayBoard>> boards = new LinkedHashMap<>();
    private final TicketStore tickets = new TicketStore();
    private final PricingEngine pricing;
    private final PaymentService payments;
    private final FakeProvider provider;
    private final IdempotencyStore idempotency;
    private final Allocator allocator;
    private final ReservationService reservations;
    private final PaidToken paidTokens;
    private final ConcurrentHashMap<String, Debt> deferred = new ConcurrentHashMap<>(); // by ticket id
    private final ConcurrentHashMap<String, WaitingExit> waitingExits = new ConcurrentHashMap<>(); // by printed ticket id
    private final AtomicLong lastPurge = new AtomicLong();
    private final ConcurrentHashMap<String, AtomicInteger> exitsByTicket = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RateWindow> entryRates = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RateWindow> exitRates = new ConcurrentHashMap<>();
    private final AtomicLong allocationConflicts = new AtomicLong();
    private volatile Metrics metrics;
    private volatile Runnable naiveExitHook = () -> { };

    /**
     * @param cfg      settings
     * @param clock    clock
     * @param layouts  the sites this service owns
     * @param bus      where occupancy events go
     * @param provider the payment provider
     * @param payments payment service over that provider
     */
    public ParkingService(ServiceConfig cfg, Clock clock, List<SiteLayout> layouts, EventBus bus, FakeProvider provider,
                          PaymentService payments) {
        this.cfg = cfg;
        this.clock = clock;
        this.provider = provider;
        this.payments = payments;
        this.pricing = PricingEngine.standard(cfg.tariff);
        this.idempotency = new IdempotencyStore(cfg.idempotencyTtlMillis);
        AllocationStrategy strategy = AllocationStrategy.named(cfg.strategy);
        this.allocator = Allocator.named(cfg.allocator, strategy);
        for (SiteLayout l : layouts) {
            Garage g = new Garage(l, clock, bus);
            garages.put(l.id(), g);
            List<DisplayBoard> b = new ArrayList<>();
            for (int f = 0; f < l.floors(); f++) {
                DisplayBoard board = new DisplayBoard(l.id(), f, l.counts()[f], false);
                bus.subscribe(board);
                b.add(board);
            }
            boards.put(l.id(), b);
        }
        this.reservations = new ReservationService(garages, strategy, clock, cfg.reservationQuota, cfg.holdLeadMinutes,
                cfg.noShowGraceMinutes, cfg.protectWindowMinutes);
        this.paidTokens = new PaidToken(cfg.siteSecret);
    }

    // ------------------------------------------------------------------ entry

    /**
     * A car at an entry gate.
     *
     * @param siteId        site
     * @param gateId        gate
     * @param v             vehicle
     * @param reservationId reservation code, or null
     * @param idemKey       the gate's idempotency key for this car, or null
     * @return 201 with the ticket; 409 {@code FULL}, {@code DUPLICATE_PLATE} or a reservation
     *         error; 409/422 for idempotency conflicts
     */
    public Response enter(String siteId, String gateId, Vehicle v, String reservationId, String idemKey) {
        long t0 = System.nanoTime();
        Garage g = garage(siteId);
        String key = idemKey == null ? null : siteId + "/" + gateId + "/entry/" + idemKey;
        String fp = v.plate() + "|" + v.describe() + "|" + reservationId;
        Response early = idempotent(key, fp);
        if (early != null) {
            observe("entry", t0);
            return early;
        }
        Response r;
        try {
            r = doEnter(g, gateId, v, reservationId);
        } catch (RuntimeException e) {
            abandon(key);
            throw e;
        }
        finish(key, r, r.ok() || "DUPLICATE_PLATE".equals(r.str("error")));
        count("parking_entries_total", "Entry attempts by site, gate and result", "site", siteId, "gate",
                gateLabel('E', g.layout().entryGates(), gateId),
                "result", r.ok() ? "ok" : r.str("error").toLowerCase(java.util.Locale.ROOT));
        observe("entry", t0);
        return r;
    }

    private Response doEnter(Garage g, String gateId, Vehicle v, String reservationId) {
        Ticket existing = tickets.activeFor(g.id(), v.plate());
        if (existing != null) {
            return duplicatePlate(existing.id());
        }
        String ticketId = tickets.newId(g.id());
        String other = tickets.claimPlate(g.id(), v.plate(), ticketId);
        if (other != null) {
            return duplicatePlate(other);
        }
        double occupancyAtEntry = g.occupancy();
        int spot;
        if (reservationId != null) {
            try {
                spot = reservations.checkIn(reservationId, g.id(), v, ticketId);
            } catch (IllegalStateException e) {
                tickets.releasePlate(g.id(), v.plate(), ticketId);
                return Response.error(409, e.getMessage(), "reservation " + reservationId + ": " + e.getMessage());
            }
        } else {
            Allocation a = allocateWalkIn(g, v, ticketId, SpotState.OCCUPIED);
            allocationConflicts.addAndGet(a.conflicts());
            if (!a.ok()) {
                tickets.releasePlate(g.id(), v.plate(), ticketId);
                return Response.error(409, "FULL", "no free spot for a " + v.describe());
            }
            spot = a.spot();
        }
        Ticket t = openTicket(g, gateId, v, spot, ticketId, reservationId, occupancyAtEntry, clock.nowMillis());
        return new Response(201, ticketView(t, g));
    }

    /**
     * Claims a spot that no booking due soon needs. While there are such bookings, counting the
     * free spots and taking one must be a single step, or two walk-ins at once both see one spot
     * to spare; the site's booking lock makes it one. Without such bookings no lock is taken.
     */
    private Allocation allocateWalkIn(Garage g, Vehicle v, String holder, SpotState target) {
        if (!reservations.protecting(g.id())) {
            return allocator.allocate(g, v, holder, target);
        }
        synchronized (reservations.siteLock(g.id())) {
            if (!admit(g, v)) {
                return Allocation.none(0, 0, 0);
            }
            Set<SpotType> blocked = protectedTypes(g);
            Allocator alloc = blocked.isEmpty() ? allocator
                    : Allocator.named(cfg.allocator, AllocationStrategy.excluding(allocator.strategy(), blocked));
            return alloc.allocate(g, v, holder, target);
        }
    }

    private static Response duplicatePlate(String ticketId) {
        Response r = Response.error(409, "DUPLICATE_PLATE", "plate already has an active ticket");
        r.body().put("ticketId", ticketId);
        return r;
    }

    /**
     * Whether a walk-in may take a spot, leaving bookings that are due soon their spots.
     *
     * @param g garage
     * @param v vehicle
     * @return true if some allowed type has a free spot beyond the protected ones
     */
    public boolean admit(Garage g, Vehicle v) {
        for (SpotType t : FitRules.preference(v)) {
            if (g.free(t) > reservations.protectedCount(g.id(), t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param g garage
     * @return spot types whose free bays are all needed by bookings due soon
     */
    private Set<SpotType> protectedTypes(Garage g) {
        Set<SpotType> out = EnumSet.noneOf(SpotType.class);
        for (SpotType t : SpotType.values()) {
            int p = reservations.protectedCount(g.id(), t);
            if (p > 0 && g.free(t) <= p) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * Creates the ticket for a spot already claimed (the part of an entry after allocation;
     * the simulation calls it after its own timed allocation phases).
     *
     * @param g                garage
     * @param gateId           gate
     * @param v                vehicle
     * @param spot             claimed spot
     * @param ticketId         id (already holding the spot)
     * @param reservationId    reservation or null
     * @param occupancyAtEntry occupancy before this car, for the surge multiplier
     * @param entryMillis      entry time
     * @return the ticket
     */
    public Ticket openTicket(Garage g, String gateId, Vehicle v, int spot, String ticketId, String reservationId,
                             double occupancyAtEntry, long entryMillis) {
        Ticket t = new Ticket(ticketId, g.id(), v, spot, entryMillis, gateId, cfg.tariff.surgeFor(occupancyAtEntry),
                reservationId);
        tickets.put(t);
        tickets.claimPlate(g.id(), v.plate(), ticketId);
        entryRates.computeIfAbsent(g.id(), s -> new RateWindow()).add(clock.nowMillis());
        return t;
    }

    // ------------------------------------------------------------------ exit and payment

    /**
     * A car at an exit gate: pays what is due (if anything) and leaves.
     *
     * @param siteId   site
     * @param gateId   gate
     * @param ticketId ticket
     * @param kWh      charging energy delivered (0 if none)
     * @param idemKey  the gate's idempotency key for this exit (required)
     * @return 200 {@code EXITED}; 402 {@code DECLINED}; 409 {@code PAYMENT_IN_PROGRESS},
     *         {@code ALREADY_EXITED}; 503 {@code PAYMENT_UNAVAILABLE} (retry with the same key)
     */
    public Response exit(String siteId, String gateId, String ticketId, double kWh, String idemKey) {
        long t0 = System.nanoTime();
        Garage g = garage(siteId);
        if (idemKey == null || idemKey.isBlank()) {
            return Response.error(400, "IDEMPOTENCY_KEY_REQUIRED", "an exit needs an Idempotency-Key");
        }
        String key = siteId + "/" + gateId + "/exit/" + idemKey;
        Response early = idempotent(key, ticketId + "|" + kWh);
        if (early != null) {
            observe("exit", t0);
            return early;
        }
        Response r;
        try {
            Ticket t = ticket(ticketId);
            if (!t.siteId().equals(siteId)) {
                r = Response.error(404, "NOT_FOUND", "ticket " + ticketId + " is not from site " + siteId);
            } else {
                r = cfg.exitStateCas ? doExit(g, t, gateId, kWh, key) : naiveExit(g, t, gateId, kWh, key);
            }
        } catch (RuntimeException e) {
            abandon(key);
            throw e;
        }
        boolean store = r.ok() || r.status() == 402 || "ALREADY_EXITED".equals(r.str("error"))
                || r.status() == 404;
        finish(key, r, store);
        count("parking_exits_total", "Exit attempts by site, gate and result", "site", siteId, "gate",
                gateLabel('X', g.layout().exitGates(), gateId), "result",
                r.ok() ? "ok" : r.str("error").toLowerCase(java.util.Locale.ROOT));
        observe("exit", t0);
        return r;
    }

    private Response doExit(Garage g, Ticket t, String gateId, double kWh, String requestKey) {
        long now = clock.nowMillis();
        Quote q = pricing.quote(t, now, g.layout().utcOffsetMinutes(), kWh);
        long charged = 0;
        long deferredMinor = 0;
        String chargeId = null;
        boolean left = false;
        if (q.dueMinor() > 0 || t.state() instanceof TicketState.Paying) {
            PayStep step = payStep(g, t, requestKey, now, kWh, gateId);
            if (step.refused != null) {
                return step.refused;
            }
            q = step.quote;
            charged = step.charged;
            chargeId = step.chargeId;
            left = step.left;
            if (step.open != null) {
                if (cfg.onPaymentFailure != ServiceConfig.OnPaymentFailure.DEFER) {
                    return unavailable(t, charged, "payment could not be completed; retry with the same Idempotency-Key");
                }
                deferredMinor = step.open.totalMinor();
                deferred.put(t.id(), step.open);
                count("parking_deferred_exits_total", "Exits let out with the amount billed later", "site", g.id());
            }
        }
        long dueAfter = deferredMinor;
        if (!left) {
            try {
                t.apply(s -> s.exit(now, gateId, dueAfter, dueAfter > 0));
            } catch (IllegalTransitionException e) {
                return refusal(409, e.code(), e.getMessage(), t, charged);
            }
        }
        exitsByTicket.computeIfAbsent(t.id(), k -> new AtomicInteger()).incrementAndGet();
        leave(g, t);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ticketId", t.id());
        m.put("result", "EXITED");
        m.put("gate", gateId);
        m.put("chargedMinor", charged);
        if (chargeId != null) {
            m.put("chargeId", chargeId);
        }
        m.put("deferredMinor", deferredMinor);
        m.put("quote", quoteView(q));
        return new Response(200, m);
    }

    /**
     * What a deferred exit still owes.
     *
     * @param intentKey provider key whose outcome is open: a retry must reuse it with the same amount
     * @param openMinor the amount of that key
     * @param restMinor due on top of it, because the driver stayed on after it was priced; charged
     *                  under the next key
     * @param kWh       charging energy included
     */
    private record Debt(String intentKey, long openMinor, long restMinor, double kWh) {
        long totalMinor() {
            return openMinor + restMinor;
        }
    }

    /**
     * How the payment part of an exit or a pay-station payment ended.
     *
     * @param refused  the answer to give when the payment was declined or is another request's
     * @param quote    the last price
     * @param charged  money taken by this request (one charge, or two when an older charge is found
     *                 and the driver stayed on after it)
     * @param chargeId its charge ids, or null
     * @param open     what is still open when the provider gave no answer, or null
     * @param left     the ticket is already EXITED
     */
    private record PayStep(Response refused, Quote quote, long charged, String chargeId, Debt open, boolean left) {
    }

    private static Response refusal(int status, String code, String message, Ticket t, long charged) {
        Response r = Response.error(status, code, message);
        r.body().put("ticketId", t.id());
        if (charged > 0) {
            r.body().put("chargedMinor", charged); // an older charge was found before this step failed
        }
        return r;
    }

    private static Response unavailable(Ticket t, long charged, String message) {
        return refusal(503, "PAYMENT_UNAVAILABLE", message, t, charged);
    }

    /**
     * Takes the ticket's payment slot, charges what is due and hands the slot back.
     *
     * @param exitGate the gate that lets the car out when everything is paid, or null at a pay
     *                 station
     */
    private PayStep payStep(Garage g, Ticket t, String requestKey, long now, double kWh, String exitGate) {
        int offset = g.layout().utcOffsetMinutes();
        long charged = 0;
        String chargeId = null;
        while (true) {
            TicketState.Paying slot;
            try {
                slot = (TicketState.Paying) t.apply(s -> {
                    // A payment left in flight by a request that gave up (its key was abandoned after
                    // a timeout) is taken over with the SAME intent key and amount: the provider then
                    // answers with the earlier charge if there was one, instead of charging again.
                    if (s instanceof TicketState.Paying p && (p.by().equals(requestKey) || !idempotency.seen(p.by()))) {
                        return p.continuedBy(requestKey);
                    }
                    return s.startPayment(t.nextIntentKey(), requestKey);
                }).after();
            } catch (IllegalTransitionException e) {
                return new PayStep(refusal(409, e.code(), e.getMessage(), t, charged), null, charged, chargeId, null, false);
            }
            // Price AFTER taking the payment slot, from the state the ticket was in when we took
            // it. A quote read before that can be stale: another gate may have just been paid.
            Quote q = pricing.quote(t, slot.before(), now, offset, kWh);
            if (slot.amountMinor() == 0) {
                if (q.dueMinor() == 0) {
                    t.apply(TicketState::paymentFailed); // nothing owed after all: give the slot back
                    return new PayStep(null, q, charged, chargeId, null, false);
                }
                slot = slot.priced(pricing.paysUpTo(slot.before(), now), q.dueMinor(), kWh);
                TicketState.Paying priced = slot;
                t.apply(s -> priced);
            }
            TicketState.Paying mine = slot;
            PaymentOutcome o = payments.charge(mine.intentKey(), mine.amountMinor());
            countPayment(o);
            if (o.status() == PaymentOutcome.Status.CHARGED) {
                t.recordPayment(o.amountMinor(), mine.kWh());
                charged += o.amountMinor();
                chargeId = chargeId == null ? o.chargeId() : chargeId + "," + o.chargeId();
                TicketState paid = mine.paymentSucceeded(mine.pricedAtMillis());
                if (pricing.quote(t, paid, now, offset, kWh).dueMinor() > 0) {
                    // The charge was priced earlier and the driver stayed on: keep the slot and
                    // charge the difference as the next payment, under the next key.
                    t.apply(s -> paid.startPayment(t.nextIntentKey(), requestKey));
                    continue;
                }
                // An exit gate goes from PAYING to EXITED in this one step. With PAID in between, a
                // second gate could leave with the ticket and the gate that charged would be refused.
                t.apply(s -> exitGate == null ? paid : paid.exit(now, exitGate, 0, false));
                return new PayStep(null, q, charged, chargeId, null, exitGate != null);
            }
            if (o.status() == PaymentOutcome.Status.DECLINED) {
                t.recordDecline();
                t.apply(TicketState::paymentFailed);
                return new PayStep(refusal(402, "DECLINED", "card declined", t, charged), q, charged, chargeId, null, false);
            }
            // stay PAYING with this intent: a retry of the same request resumes with the same key
            Debt open = new Debt(mine.intentKey(), mine.amountMinor(), pricing.dueBeyond(t, mine, now, offset, kWh),
                    Math.max(kWh, mine.kWh()));
            return new PayStep(null, q, charged, chargeId, open, false);
        }
    }

    private void countPayment(PaymentOutcome o) {
        String help = "Payment provider timeouts, declines and outages";
        count("parking_payments_total", "Payment outcomes", "result", o.status().name().toLowerCase(java.util.Locale.ROOT));
        if (o.timeouts() > 0) {
            count("parking_payment_failures_total", help, "reason", "timeout", o.timeouts());
        }
        if (o.status() == PaymentOutcome.Status.DECLINED) {
            count("parking_payment_failures_total", help, "reason", "declined");
        }
        if (o.status() == PaymentOutcome.Status.UNAVAILABLE) {
            count("parking_payment_failures_total", help, "reason", "unavailable");
        }
    }

    /**
     * The double-exit bug: read the state, charge with the request's own key, overwrite the
     * state. Two gates exiting the same ticket at once both charge and both open.
     */
    private Response naiveExit(Garage g, Ticket t, String gateId, double kWh, String requestKey) {
        long now = clock.nowMillis();
        if (!t.state().active()) {
            return Response.error(409, "ALREADY_EXITED", "ticket already exited");
        }
        Quote q = pricing.quote(t, now, g.layout().utcOffsetMinutes(), kWh);
        naiveExitHook.run();
        long charged = 0;
        if (q.dueMinor() > 0) {
            PaymentOutcome o = payments.charge(requestKey, q.dueMinor());
            if (o.status() == PaymentOutcome.Status.CHARGED) {
                t.recordPayment(o.amountMinor());
                charged = o.amountMinor();
            }
        }
        t.forceState(new TicketState.Exited(now, gateId, 0));
        exitsByTicket.computeIfAbsent(t.id(), k -> new AtomicInteger()).incrementAndGet();
        leave(g, t);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ticketId", t.id());
        m.put("result", "EXITED");
        m.put("gate", gateId);
        m.put("chargedMinor", charged);
        return new Response(200, m);
    }

    private void leave(Garage g, Ticket t) {
        if (t.spot() >= 0) {
            if (allocator.conditionalRelease()) {
                g.release(t.spot(), t.id());
            } else {
                g.blindRelease(t.spot(), t.id());
            }
        }
        tickets.releasePlate(g.id(), t.vehicle().plate(), t.id());
        exitRates.computeIfAbsent(g.id(), s -> new RateWindow()).add(clock.nowMillis());
    }

    /**
     * A pay station: pays what is due now; the driver then has the paid grace period to leave.
     *
     * @param ticketId ticket
     * @param kWh      energy
     * @param idemKey  the pay station's idempotency key
     * @return 200 {@code PAID} with a paid token; 402; 409; 503
     */
    public Response pay(String ticketId, double kWh, String idemKey) {
        long t0 = System.nanoTime();
        if (idemKey == null || idemKey.isBlank()) {
            return Response.error(400, "IDEMPOTENCY_KEY_REQUIRED", "a payment needs an Idempotency-Key");
        }
        Ticket t = ticket(ticketId);
        String key = t.siteId() + "/paystation/pay/" + idemKey;
        Response early = idempotent(key, ticketId + "|" + kWh);
        if (early != null) {
            observe("pay", t0);
            return early;
        }
        Response r;
        try {
            Garage g = garage(t.siteId());
            long now = clock.nowMillis();
            Quote q = pricing.quote(t, now, g.layout().utcOffsetMinutes(), kWh);
            if (!t.state().active()) {
                r = Response.error(409, "ALREADY_EXITED", "ticket already exited");
            } else if (q.dueMinor() == 0 && !(t.state() instanceof TicketState.Paying)) {
                r = paidView(g, t, 0, null, q, now, kWh);
            } else {
                PayStep step = payStep(g, t, key, now, kWh, null);
                if (step.refused != null) {
                    r = step.refused;
                } else if (step.open != null) {
                    r = unavailable(t, step.charged, "retry with the same Idempotency-Key");
                } else {
                    r = paidView(g, t, step.charged, step.chargeId, step.quote, now, kWh);
                }
            }
        } catch (RuntimeException e) {
            abandon(key);
            throw e;
        }
        finish(key, r, r.ok() || r.status() == 402);
        observe("pay", t0);
        return r;
    }

    private Response paidView(Garage g, Ticket t, long charged, String chargeId, Quote q, long now, double kWh) {
        // not simply now + 15 min: with nothing to pay, the receipt must not promise more than the exit honours
        long until = pricing.nothingDueUntil(t, now, g.layout().utcOffsetMinutes(), kWh);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ticketId", t.id());
        m.put("result", "PAID");
        m.put("chargedMinor", charged);
        if (chargeId != null) {
            m.put("chargeId", chargeId);
        }
        m.put("paidUntil", java.time.Instant.ofEpochMilli(until).toString());
        m.put("paidToken", paidTokens.sign(t.id(), until));
        m.put("quote", quoteView(q));
        return new Response(200, m);
    }

    /**
     * The driver reports the ticket lost.
     *
     * @param ticketId ticket (found by the plate camera)
     * @return 200 with the new state, or 409
     */
    public Response reportLost(String ticketId) {
        Ticket t = ticket(ticketId);
        try {
            t.apply(TicketState::reportLost);
        } catch (IllegalTransitionException e) {
            return Response.error(409, e.code(), e.getMessage());
        }
        return new Response(200, ticketView(t, garage(t.siteId())));
    }

    /**
     * @param ticketId ticket
     * @param kWh      energy
     * @return 200 with what is due now; 409 {@code ALREADY_EXITED} once the car has left
     */
    public Response quote(String ticketId, double kWh) {
        long t0 = System.nanoTime();
        Ticket t = ticket(ticketId);
        if (!t.state().active()) {
            return refusal(409, "ALREADY_EXITED", "ticket already exited", t, 0);
        }
        Quote q = pricing.quote(t, clock.nowMillis(), garage(t.siteId()).layout().utcOffsetMinutes(), kWh);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ticketId", t.id());
        m.put("state", t.state().name());
        m.putAll(quoteView(q));
        observe("quote", t0);
        return new Response(200, m);
    }

    /**
     * Retries every deferred charge (same intent keys and amounts, so nothing is charged twice).
     * A decline closes its key like at a gate, so the next call tries the card under a new one.
     *
     * @return amount collected
     */
    public synchronized long settleDeferred() {
        long collected = 0;
        for (String ticketId : new ArrayList<>(deferred.keySet())) {
            Ticket t = ticket(ticketId);
            Debt d = deferred.get(ticketId);
            while (d != null) {
                PaymentOutcome o = payments.charge(d.intentKey(), d.openMinor());
                if (o.status() == PaymentOutcome.Status.CHARGED) {
                    t.recordPayment(o.amountMinor(), d.kWh());
                    collected += o.amountMinor();
                    d = d.restMinor() == 0 ? null : new Debt(t.nextIntentKey(), d.restMinor(), 0, d.kWh());
                    if (d != null) {
                        deferred.put(ticketId, d);
                    }
                } else {
                    if (o.status() == PaymentOutcome.Status.DECLINED) {
                        t.recordDecline();
                        deferred.put(ticketId, new Debt(t.nextIntentKey(), d.openMinor(), d.restMinor(), d.kWh()));
                    }
                    break;
                }
            }
            if (d == null) {
                deferred.remove(ticketId);
            }
        }
        return collected;
    }

    /** @return amount still to collect from deferred exits */
    public long deferredMinor() {
        return deferred.values().stream().mapToLong(Debt::totalMinor).sum();
    }

    // ------------------------------------------------------------------ reservations

    /**
     * Books a spot type.
     *
     * @param siteId      site
     * @param type        type
     * @param startMillis expected arrival
     * @return 201 with the reservation, or 409 {@code QUOTA} or {@code FULL}
     */
    public Response reserve(String siteId, SpotType type, long startMillis) {
        Garage g = garage(siteId);
        try {
            Reservation r = reservations.reserve(siteId, type, startMillis);
            return new Response(201, reservationView(r, g));
        } catch (IllegalStateException e) {
            return Response.error(409, e.getMessage(), "FULL".equals(e.getMessage())
                    ? "no free " + type.label() + " spot to hold now"
                    : "the reservation quota for " + type.label() + " is used up");
        }
    }

    /**
     * @param id reservation id
     * @return 200 with its state, or 404
     */
    public Response reservation(String id) {
        Reservation r = reservations.get(id);
        if (r == null) {
            return Response.error(404, "NOT_FOUND", "no reservation " + id);
        }
        return new Response(200, reservationView(r, garage(r.siteId())));
    }

    /**
     * Housekeeping, called every second: moves reservations into their holds, releases no-shows,
     * applies offline exits that had to wait, and once a minute drops old idempotency keys.
     */
    public void tick() {
        reservations.tick();
        for (Map.Entry<String, WaitingExit> e : waitingExits.entrySet()) {
            WaitingExit x = e.getValue();
            if (tickets.get(e.getKey()) != null && waitingExits.remove(e.getKey(), x)) {
                offlineExit(e.getKey(), x.gateId(), x.atMillis(), x.paidToken(), x.kWh());
            }
        }
        long now = clock.nowMillis();
        long last = lastPurge.get();
        if (now - last >= 60_000 && lastPurge.compareAndSet(last, now)) {
            idempotency.purge(now);
        }
    }

    // ------------------------------------------------------------------ gates offline

    /**
     * Leases spots to a gate for offline use: they are HELD for the gate, which may hand them
     * out on its own while its network is down. The lease is not revoked while the gate is
     * unreachable (it cannot be told), only after it reconnects and returns them.
     *
     * @param siteId site
     * @param gateId gate
     * @param n      spots wanted
     * @return spot indices leased
     */
    public List<Integer> leaseSpots(String siteId, String gateId, int n) {
        Garage g = garage(siteId);
        List<Integer> out = new ArrayList<>();
        Vehicle any = Vehicle.car("LEASE");
        for (int i = 0; i < n; i++) {
            Allocation a = allocateWalkIn(g, any, "lease:" + gateId, SpotState.HELD);
            if (!a.ok()) {
                break;
            }
            out.add(a.spot());
        }
        return out;
    }

    /** An offline exit that cannot be applied yet; {@link #tick} tries it again. */
    private record WaitingExit(String gateId, long atMillis, String paidToken, double kWh) {
    }

    /** @return offline exits that wait for their ticket (or for a payment in flight on it) */
    public int waitingExits() {
        return waitingExits.size();
    }

    /**
     * Applies an exit that an offline gate let through (called by the reconciler).
     *
     * @param ticketId  ticket id read at the gate
     * @param gateId    gate
     * @param atMillis  exit time, already corrected for the gate's clock skew
     * @param paidToken token read from the ticket, or null
     * @param kWh       charging energy the gate was told (0 if none)
     * @return {@code resolution} and {@code detail}
     */
    public Map<String, Object> offlineExit(String ticketId, String gateId, long atMillis, String paidToken, double kWh) {
        WaitingExit again = new WaitingExit(gateId, atMillis, paidToken, kWh);
        Ticket t = tickets.get(ticketId);
        if (t == null) {
            // the gate that printed this ticket may still be offline: its journal brings the entry
            waitingExits.put(ticketId, again);
            return resolution("UNKNOWN_TICKET", "kept until the entry gate uploads its journal");
        }
        if (!t.state().active()) {
            return resolution(t.state() instanceof TicketState.Exited ? "DUPLICATE_EXIT_IGNORED" : "VOIDED",
                    "ticket is " + t.state().name());
        }
        // The key is registered like a gate's, so no gate takes this payment for an abandoned one.
        String key = "reconcile:" + t.id();
        if (idempotency.begin(key, "", clock.nowMillis()) != IdempotencyStore.Begin.NEW) {
            waitingExits.put(ticketId, again);
            return resolution("PAYMENT_IN_PROGRESS", "tried again in a moment");
        }
        try {
            Map<String, Object> m = offlineExit(garage(t.siteId()), t, key, again);
            if ("PAYMENT_IN_PROGRESS".equals(m.get("resolution"))) {
                waitingExits.put(ticketId, again);
            }
            return m;
        } finally {
            idempotency.abandon(key);
        }
    }

    private Map<String, Object> offlineExit(Garage g, Ticket t, String key, WaitingExit x) {
        long at = x.atMillis();
        try {
            boolean paying = t.state() instanceof TicketState.Paying; // an open payment is settled first
            if (!paying && paidTokens.valid(t.id(), x.paidToken(), at)) {
                t.apply(s -> s.exit(at, x.gateId(), 0, !(s instanceof TicketState.Paying)));
                leave(g, t);
                return resolution("EXITED_PREPAID", "paid token verified offline");
            }
            Quote q = pricing.quote(t, at, g.layout().utcOffsetMinutes(), x.kWh());
            PayStep step = q.dueMinor() == 0 && !paying ? new PayStep(null, q, 0, null, null, false)
                    : payStep(g, t, key, at, x.kWh(), x.gateId());
            if (step.refused == null && step.open == null && !step.left) {
                t.apply(s -> s.exit(at, x.gateId(), 0, false));
                leave(g, t);
                return resolution("EXITED_NOTHING_DUE", q.minutes() + " min");
            }
            if (step.left) {
                leave(g, t);
                return resolution("EXITED_CHARGED_LATER", "charged " + step.charged + " for " + q.minutes() + " min");
            }
            if (step.refused != null && step.refused.status() == 409) {
                return resolution(step.refused.str("error"), step.refused.str("message"));
            }
            // The car is gone: an outage or a decline leaves a debt. A decline closed its key and gave
            // the payment slot back, so a pay station may start or finish a payment before we record
            // the debt: then the ticket is no longer in the state we priced, and we try again.
            TicketState priced = t.state();
            long due = pricing.quote(t, priced, at, g.layout().utcOffsetMinutes(), x.kWh()).dueMinor();
            Debt debt = step.open != null ? step.open : new Debt(t.nextIntentKey(), due, 0, x.kWh());
            t.apply(s -> {
                if (step.open == null && (s != priced || s instanceof TicketState.Paying || due == 0)) {
                    throw new IllegalTransitionException("PAYMENT_IN_PROGRESS", "tried again in a moment");
                }
                return s.exit(at, x.gateId(), debt.totalMinor(), true);
            });
            deferred.put(t.id(), debt);
            leave(g, t);
            return resolution("DEBT_RECORDED", debt.totalMinor() + " owed by plate " + t.vehicle().plate());
        } catch (IllegalTransitionException e) {
            return resolution(e.code(), e.getMessage()); // another gate moved the ticket meanwhile
        }
    }

    private static Map<String, Object> resolution(String resolution, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("resolution", resolution);
        m.put("detail", detail);
        return m;
    }

    // ------------------------------------------------------------------ views and helpers

    private Response idempotent(String key, String fp) {
        if (key == null) {
            return null;
        }
        return switch (idempotency.begin(key, fp, clock.nowMillis())) {
            case NEW -> null;
            case REPLAY -> {
                IdempotencyStore.Stored s = idempotency.answer(key);
                if (s == null) {
                    yield idempotent(key, fp); // it expired between the two reads: start over
                }
                count("parking_idempotent_replays_total", "Requests answered from the idempotency store");
                yield new Response(s.status(), s.body(), true);
            }
            case IN_PROGRESS -> Response.error(409, "IN_PROGRESS", "the same request is still running; retry");
            case MISMATCH -> Response.error(422, "IDEMPOTENCY_KEY_REUSED", "this key was used for another request");
        };
    }

    private void finish(String key, Response r, boolean store) {
        if (key == null) {
            return;
        }
        if (store) {
            idempotency.complete(key, new IdempotencyStore.Stored(r.status(), r.body()));
        } else {
            idempotency.abandon(key);
        }
    }

    private void abandon(String key) {
        if (key != null) {
            idempotency.abandon(key);
        }
    }

    /**
     * @param siteId site
     * @return the garage
     * @throws NoSuchElementException for an unknown site
     */
    public Garage garage(String siteId) {
        Garage g = garages.get(siteId);
        if (g == null) {
            throw new NoSuchElementException("unknown site " + siteId);
        }
        return g;
    }

    /**
     * @param id ticket id
     * @return the ticket
     * @throws NoSuchElementException if unknown
     */
    public Ticket ticket(String id) {
        Ticket t = tickets.get(id);
        if (t == null) {
            throw new NoSuchElementException("unknown ticket " + id);
        }
        return t;
    }

    /**
     * @param t ticket
     * @param g its garage
     * @return JSON view
     */
    public Map<String, Object> ticketView(Ticket t, Garage g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ticketId", t.id());
        m.put("site", t.siteId());
        m.put("plate", t.vehicle().plate());
        m.put("vehicle", t.vehicle().describe());
        if (t.spot() >= 0) {
            SpotInfo s = g.info(t.spot());
            m.put("spot", s.id());
            m.put("floor", s.floor());
            m.put("spotType", s.type().label());
        }
        m.put("entryGate", t.entryGate());
        m.put("entryAt", java.time.Instant.ofEpochMilli(t.entryMillis()).toString());
        m.put("surge", t.surge());
        m.put("state", t.state().name());
        m.put("paidMinor", t.paidMinor());
        if (t.reservationId() != null) {
            m.put("reservationId", t.reservationId());
        }
        return m;
    }

    /**
     * @param q quote
     * @return JSON view
     */
    public static Map<String, Object> quoteView(Quote q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("minutes", q.minutes());
        m.put("surge", q.surge());
        m.put("parkingMinor", q.parkingMinor());
        m.put("energyMinor", q.energyMinor());
        m.put("feesMinor", q.feesMinor());
        m.put("totalMinor", q.totalMinor());
        m.put("paidMinor", q.paidMinor());
        m.put("dueMinor", q.dueMinor());
        List<Object> lines = new ArrayList<>();
        for (QuoteLine l : q.lines()) {
            Map<String, Object> lm = new LinkedHashMap<>();
            lm.put("rule", l.rule());
            lm.put("text", l.text());
            lm.put("amountMinor", l.amountMinor());
            lines.add(lm);
        }
        m.put("lines", lines);
        return m;
    }

    private Map<String, Object> reservationView(Reservation r, Garage g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reservationId", r.id());
        m.put("site", r.siteId());
        m.put("spotType", r.type().label());
        m.put("start", java.time.Instant.ofEpochMilli(r.startMillis()).toString());
        m.put("state", r.state().name());
        if (r.spot() >= 0) {
            m.put("spot", g.info(r.spot()).id());
        }
        if (r.ticketId() != null) {
            m.put("ticketId", r.ticketId());
        }
        return m;
    }

    /**
     * @param siteId site
     * @return what each floor's board shows
     */
    public List<Map<String, Object>> boards(String siteId) {
        garage(siteId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (DisplayBoard b : boards.get(siteId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("floor", b.floor());
            m.put("free", b.view());
            out.add(m);
        }
        return out;
    }

    /**
     * The invariants the load test checks.
     *
     * @return double-assigned spots, double charges, tickets that exited more than once,
     *         active tickets, deferred amount
     */
    public Map<String, Object> audit() {
        long doubleAssigned = 0;
        int occupied = 0;
        for (Garage g : garages.values()) {
            doubleAssigned += g.doubleAssignments();
            for (int i = 0; i < g.size(); i++) {
                if (g.slot(i).state() == SpotState.OCCUPIED) {
                    occupied++;
                }
            }
        }
        long active = tickets.all().stream().filter(t -> t.state().active()).count();
        long multiExit = exitsByTicket.values().stream().filter(a -> a.get() > 1).count();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("doubleAssignedSpots", doubleAssigned);
        m.put("doubleCharges", provider.doubleCharges());
        m.put("ticketsExitedTwice", multiExit);
        m.put("activeTickets", active);
        m.put("occupiedSpots", occupied);
        m.put("charges", provider.charges());
        m.put("chargedMinor", provider.chargedMinor());
        m.put("deferredMinor", deferredMinor());
        m.put("allocationConflicts", allocationConflicts.get());
        m.put("idempotentReplays", idempotency.replays());
        return m;
    }

    /** @return every site */
    public Map<String, Garage> garages() {
        return garages;
    }

    /** @return tickets */
    public TicketStore tickets() {
        return tickets;
    }

    /** @return the allocator */
    public Allocator allocator() {
        return allocator;
    }

    /** @return the idempotency store */
    public IdempotencyStore idempotency() {
        return idempotency;
    }

    /** @return the payment service */
    public PaymentService payments() {
        return payments;
    }

    /** @return the provider */
    public FakeProvider provider() {
        return provider;
    }

    /** @return pricing */
    public PricingEngine pricing() {
        return pricing;
    }

    /** @return reservations */
    public ReservationService reservations() {
        return reservations;
    }

    /** @return paid-token signer */
    public PaidToken paidTokens() {
        return paidTokens;
    }

    /** @return settings */
    public ServiceConfig config() {
        return cfg;
    }

    /** @return the clock */
    public Clock clock() {
        return clock;
    }

    /** @return lost allocation races so far */
    public long allocationConflicts() {
        return allocationConflicts.get();
    }

    /**
     * @param ticketId ticket
     * @return times it exited (more than 1 only with the naive exit)
     */
    public int exits(String ticketId) {
        AtomicInteger a = exitsByTicket.get(ticketId);
        return a == null ? 0 : a.get();
    }

    /**
     * Test hook for the naive exit: runs after the state was read and before it is written.
     *
     * @param hook hook
     */
    public void naiveExitHook(Runnable hook) {
        this.naiveExitHook = hook;
    }

    // ------------------------------------------------------------------ metrics

    private void count(String name, String help, String... labels) {
        count(name, help, labels, 1);
    }

    private void count(String name, String help, String l1, String v1, long n) {
        count(name, help, new String[] {l1, v1}, n);
    }

    private void count(String name, String help, String[] labels, long n) {
        Metrics m = metrics;
        if (m != null) {
            m.counter(name, help, labels).add(n);
        }
    }

    /** The gate id comes from the client: only the site's own lanes get a series of their own. */
    private static String gateLabel(char lane, int lanes, String gateId) {
        for (int i = 1; i <= lanes; i++) {
            if ((lane + Integer.toString(i)).equals(gateId)) {
                return gateId;
            }
        }
        return "other";
    }

    private void observe(String op, long t0) {
        Metrics m = metrics;
        if (m != null) {
            m.histogram("parking_gate_operation_seconds", "Latency of gate operations inside the service", "op", op)
                    .record((System.nanoTime() - t0) / 1000);
        }
    }

    /**
     * Registers the gauges: spots by site, floor, type and state; occupancy; entries and exits
     * per minute; conflicts; double assignments; double charges; deferred money.
     *
     * @param m registry
     */
    public void registerMetrics(Metrics m) {
        this.metrics = m;
        m.gauge("parking_spots", "Spots by site, floor, type and state", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Garage g : garages.values()) {
                for (int f = 0; f < g.layout().floors(); f++) {
                    for (SpotType t : SpotType.values()) {
                        if (g.layout().counts()[f][t.ordinal()] == 0) {
                            continue;
                        }
                        int[] c = g.countByState(f, t);
                        for (SpotState s : SpotState.values()) {
                            out.add(new Metrics.Sample(Map.of("site", g.id(), "floor", Integer.toString(f), "type",
                                    t.label(), "state", s.label()), c[s.ordinal()]));
                        }
                    }
                }
            }
            return out;
        });
        m.gauge("parking_occupancy_ratio", "Share of a site's spots not free", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Garage g : garages.values()) {
                out.add(new Metrics.Sample(Map.of("site", g.id()), Math.round(g.occupancy() * 10_000) / 10_000.0));
            }
            return out;
        });
        m.gauge("parking_entries_per_minute", "Entries in the last 60 s by site", () -> rates(entryRates));
        m.gauge("parking_exits_per_minute", "Exits in the last 60 s by site", () -> rates(exitRates));
        m.computed("parking_allocation_conflicts_total", "counter", "Lost compare-and-set races while allocating",
                () -> List.of(new Metrics.Sample(Map.of(), allocationConflicts.get())));
        m.computed("parking_double_assignments_total", "counter", "Spots given to a second car while occupied",
                () -> List.of(new Metrics.Sample(Map.of(), garages.values().stream()
                        .mapToLong(Garage::doubleAssignments).sum())));
        m.computed("parking_double_charges_total", "counter", "Payment intents charged more than once",
                () -> List.of(new Metrics.Sample(Map.of(), provider.doubleCharges())));
        m.gauge("parking_deferred_minor", "Money owed by deferred exits, in minor units", () -> List.of(
                new Metrics.Sample(Map.of(), deferredMinor())));
    }

    private List<Metrics.Sample> rates(Map<String, RateWindow> w) {
        List<Metrics.Sample> out = new ArrayList<>();
        long now = clock.nowMillis();
        for (String site : garages.keySet()) {
            RateWindow r = w.get(site);
            out.add(new Metrics.Sample(Map.of("site", site), r == null ? 0 : r.perMinute(now)));
        }
        return out;
    }
}
