// Author: Animesh Kumar Dubey
package com.tutorials.tickets.booking;

import com.tutorials.tickets.catalog.Catalog;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.catalog.Show;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.InventoryDb;
import com.tutorials.tickets.routing.ShowRouter;
import com.tutorials.tickets.tickets.TicketIssuer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * The booking saga, orchestrated: hold (done by the buyer before checkout), take payment,
 * confirm the seats, issue the tickets.
 *
 * <pre>
 *  start ──► PAY ──approved──► CONFIRM ──owned or still free──► ISSUE ──► CONFIRMED
 *             │  └timeout: retry same key, then ask status     │
 *             └declined: release hold ──► PAYMENT_DECLINED      └taken: refund ──► REFUNDED
 *
 *  cancel ──► CANCELLING ──► REVOKE the tickets ──► REFUND ──► FREE the seats ──► REFUNDED
 * </pre>
 *
 * <ul>
 *   <li>Checkout is idempotent per {@code (user, idempotency key)}: a client that retries
 *       after a lost response gets the same booking, never a second one. The same key with
 *       another hold is a client mistake and is refused (422).</li>
 *   <li>The payment's idempotency key is the booking id, so a charge retried after a
 *       timeout is charged at most once.</li>
 *   <li>Payment is not the pivot, confirming the seats is: once a seat is sold to the
 *       booking, everything after it (issuing tickets) is retried until it works, by the
 *       client's retry or by {@link #recover}. Before it, every failure has a compensation:
 *       release the hold, or refund the charge.</li>
 *   <li>At checkout start the hold is extended to cover the payment window. That makes the
 *       race (the hold expires while the payment is in flight) rare, not impossible: a
 *       payment can always take longer than any window. The confirm step handles it.</li>
 *   <li>A cancel is written down first ({@code CANCELLING}); from then on there is only
 *       forward, by the caller, by a repeated cancel or by {@link #recover}. The tickets are
 *       revoked before the money goes back, so nobody has both. The seats are freed last, so
 *       a new ticket for a seat can only exist once the old one is worth nothing. Every step
 *       can be repeated: a revoked ticket stays revoked, the refund has the booking id as its
 *       key, and a seat is freed only while it is still sold to this booking.</li>
 * </ul>
 * The steps are separate methods so that the simulations can schedule each one at a
 * virtual time; {@link #runToEnd} runs them back to back for the HTTP service.
 *
 * <p>Thread-safe: bookings live in concurrent maps and each booking is its own monitor.
 *
 * @author Animesh Kumar Dubey
 */
public final class BookingService {

    /** Settings. */
    public static final class Config {
        /** At checkout start the hold is extended to now plus this. */
        public long paymentWindowMicros = 15 * 60 * 1_000_000L;
        /** Charge requests per booking before asking the provider for the status. */
        public int maxPaymentAttempts = 3;
        /** Confirm attempts while the hold node is down, before refunding. */
        public int maxConfirmAttempts = 3;
        /** Tickets are valid from this long before the show starts (seconds). */
        public long admitBeforeSec = 3 * 3_600;
        /** ... until this long after it starts (seconds). */
        public long admitAfterSec = 4 * 3_600;
    }

    /** The step to run next. */
    public enum Next {
        /** Send (or resend, same key) the charge. */
        PAY,
        /** Sell the seats to the booking. */
        CONFIRM,
        /** Issue and store the tickets. */
        ISSUE,
        /** Cancelling: revoke the tickets. */
        REVOKE,
        /** Cancelling: pay the money back. */
        REFUND,
        /** Cancelling: put the seats back on sale. */
        FREE,
        /** Final state reached. */
        DONE
    }

    /** A checkout that cannot start. */
    public static final class CheckoutException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int httpStatus;

        /**
         * @param httpStatus status for the HTTP layer
         * @param message    reason
         */
        public CheckoutException(int httpStatus, String message) {
            super(message);
            this.httpStatus = httpStatus;
        }

        /** @return status for the HTTP layer */
        public int httpStatus() {
            return httpStatus;
        }
    }

    /**
     * The result of {@link #start}.
     *
     * @param booking the booking
     * @param replay  true when the idempotency key was seen before (same booking returned)
     */
    public record Started(Booking booking, boolean replay) {
    }

    private final Catalog catalog;
    private final HoldService holds;
    private final PaymentGateway gateway;
    private final TicketIssuer signer;
    private final Config config;
    private final Map<String, Map<String, Booking>> shards = new ConcurrentHashMap<>();
    private final Map<String, Booking> byId = new ConcurrentHashMap<>();
    private final Map<String, Booking> byIdempotencyKey = new ConcurrentHashMap<>();
    /** Bookings not in a final state yet, for {@link #recover}. */
    private final Map<String, Booking> unfinished = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private final Map<BookingStatus, AtomicLong> ended = new ConcurrentHashMap<>();
    private final AtomicLong replays = new AtomicLong();
    private final AtomicLong paymentRetries = new AtomicLong();
    private final AtomicLong ticketsIssued = new AtomicLong();
    private final AtomicLong cancelled = new AtomicLong();

    /**
     * @param catalog shows
     * @param holds   the hold service
     * @param gateway the payment provider
     * @param signer  signs tickets ({@code TicketSigner})
     * @param config  settings
     */
    public BookingService(Catalog catalog, HoldService holds, PaymentGateway gateway, TicketIssuer signer,
                          Config config) {
        this.catalog = catalog;
        this.holds = holds;
        this.gateway = gateway;
        this.signer = signer;
        this.config = config;
        for (BookingStatus s : BookingStatus.values()) {
            if (s.terminal()) {
                ended.put(s, new AtomicLong());
            }
        }
    }

    /** @return the payment provider */
    public PaymentGateway gateway() {
        return gateway;
    }

    /** @return the hold service */
    public HoldService holds() {
        return holds;
    }

    /** @return the settings */
    public Config config() {
        return config;
    }

    /**
     * Starts checkout for a hold: checks it, writes the booking, extends the hold.
     *
     * @param userId         buyer
     * @param showId         show
     * @param holdToken      the buyer's hold
     * @param idempotencyKey client key; the same key returns the same booking
     * @param now            microseconds
     * @return the booking and whether it is a replay
     * @throws CheckoutException 404 unknown show, 409 hold unknown or expired, 403 hold of
     *                           another user, 422 key already used for another hold
     */
    public Started start(String userId, String showId, String holdToken, String idempotencyKey, long now) {
        String dedupe = userId + "|" + idempotencyKey;
        Booking existing = byIdempotencyKey.get(dedupe);
        if (existing != null) {
            return replay(existing, showId, holdToken);
        }
        Show show = catalog.show(showId);
        if (show == null) {
            throw new CheckoutException(404, "no show " + showId);
        }
        Map<String, Object> hold = holds.describeHold(showId, holdToken, now);
        if (hold == null) {
            throw new CheckoutException(409, "the hold has expired or does not exist; choose seats again");
        }
        if (!userId.equals(hold.get("userId"))) {
            throw new CheckoutException(403, "this hold belongs to another user");
        }
        @SuppressWarnings("unchecked")
        List<String> seats = (List<String>) hold.get("seats");
        String id = "bk-" + ids.incrementAndGet();
        Booking b = new Booking(id, userId, showId, show.cityId(), seats, holdToken, (Long) hold.get("amountMinor"),
                idempotencyKey, now);
        // The booking's monitor is held until it is complete: a second request with the same key
        // gets the booking from the map at once, and its first step waits here.
        synchronized (b) {
            Booking raced = byIdempotencyKey.putIfAbsent(dedupe, b);
            if (raced != null) {
                return replay(raced, showId, holdToken);
            }
            byId.put(id, b);
            unfinished.put(id, b);
            shards.computeIfAbsent(ShowRouter.bookingShard(catalog.city(show.cityId()).region()),
                    k -> new ConcurrentHashMap<>()).put(id, b);
            holds.extend(showId, holdToken, now + config.paymentWindowMicros, now);
            b.log(now, "booking " + id + " for " + seats + " (" + b.amountMinor + " minor), hold " + holdToken
                    + " extended for the payment window");
        }
        return new Started(b, false);
    }

    private Started replay(Booking b, String showId, String holdToken) {
        if (!b.showId.equals(showId) || !b.holdToken.equals(holdToken)) {
            throw new CheckoutException(422, "this Idempotency-Key was already used for another hold");
        }
        replays.incrementAndGet();
        return new Started(b, true);
    }

    /**
     * One charge attempt (the key is the booking id, so retries never charge twice).
     *
     * @param b   booking
     * @param now microseconds
     * @return the next step
     */
    public Next pay(Booking b, long now) {
        synchronized (b) {
            if (b.status != BookingStatus.PENDING_PAYMENT) {
                return next(b);
            }
            b.paymentAttempts++;
            PaymentGateway.Answer a = gateway.charge(b.id, b.amountMinor);
            if (a.status() == PaymentGateway.Status.TIMEOUT) {
                if (b.paymentAttempts < config.maxPaymentAttempts) {
                    paymentRetries.incrementAndGet();
                    b.log(now, "payment attempt " + b.paymentAttempts + " timed out; retry with the same key");
                    return Next.PAY;
                }
                a = gateway.status(b.id);
                b.log(now, "payment attempt " + b.paymentAttempts + " timed out; status by key: " + a.status());
            }
            switch (a.status()) {
                case APPROVED -> {
                    b.status = BookingStatus.PAID;
                    b.chargeId = a.chargeId();
                    b.log(now, "payment approved " + a.chargeId());
                    return Next.CONFIRM;
                }
                case DECLINED -> {
                    holds.release(b.showId, b.holdToken, now);
                    end(b, BookingStatus.PAYMENT_DECLINED, "card declined", now);
                    return Next.DONE;
                }
                default -> {
                    gateway.refund(b.id); // nothing to refund unless a late charge appears; harmless
                    holds.release(b.showId, b.holdToken, now);
                    end(b, BookingStatus.PAYMENT_FAILED, "no answer from the payment provider", now);
                    return Next.DONE;
                }
            }
        }
    }

    /**
     * Sells the seats to the booking: only if the hold token still owns them, or they are
     * still free. Otherwise the payment is refunded.
     *
     * @param b   booking
     * @param now microseconds
     * @return the next step
     */
    public Next confirm(Booking b, long now) {
        synchronized (b) {
            if (b.status != BookingStatus.PAID) {
                return next(b);
            }
            b.confirmAttempts++;
            HoldService.ConfirmResult r = holds.confirm(b.showId, b.seatIds, b.holdToken, b.id, b.userId, now);
            switch (r.outcome()) {
                case CONFIRMED, REACQUIRED -> {
                    b.seatVersions = r.versions();
                    if (!b.seatsSold) { // a repeated confirm is the same sale
                        b.seatsSold = true;
                        b.log(now, "seats " + b.seatIds + " sold to " + b.id
                                + (r.outcome() == HoldService.ConfirmOutcome.REACQUIRED
                                ? " (the hold had lapsed but the seats were still free)" : " (hold token matched)"));
                    }
                    return Next.ISSUE;
                }
                case NODE_DOWN -> {
                    if (b.confirmAttempts < config.maxConfirmAttempts) {
                        b.log(now, "hold node down; confirm will be retried");
                        return Next.CONFIRM;
                    }
                    gateway.refund(b.id);
                    end(b, BookingStatus.REFUNDED, "seats could not be confirmed; refunded", now);
                    return Next.DONE;
                }
                default -> {
                    gateway.refund(b.id);
                    end(b, BookingStatus.REFUNDED, "seats " + r.conflicts() + " are now held or sold by someone else;"
                            + " payment refunded", now);
                    return Next.DONE;
                }
            }
        }
    }

    /**
     * Issues one signed ticket per seat and stores it (retried until it works: the seats
     * are already sold to this booking).
     *
     * @param b   booking
     * @param now microseconds
     * @return {@link Next#DONE}, or {@link Next#REVOKE} when the booking has to be taken back
     */
    public Next issue(Booking b, long now) {
        synchronized (b) {
            if (b.status != BookingStatus.PAID || !b.seatsSold) { // no ticket before the sale is known here
                return next(b);
            }
            Show show = catalog.show(b.showId);
            Screen screen = catalog.screenOf(b.showId);
            InventoryDb db = holds.db();
            List<Booking.Ticket> issued = new ArrayList<>();
            for (String seat : b.seatIds) {
                String ticketId = ticketId(b, seat);
                String qr = signer.sign(ticketId, b.showId, seat, b.id, show.startsAtEpochS() - config.admitBeforeSec,
                        show.startsAtEpochS() + config.admitAfterSec);
                if (!db.insertTicket(new InventoryDb.TicketRow(ticketId, b.id, b.showId, screen.seat(seat).index()),
                        now)) {
                    // Only reachable with the other safeguards switched off: the unique key caught a double sale.
                    // Taken back like a cancel, or the tickets stored so far and the seats would stay behind.
                    return takeBack(b, "seat " + seat + " already has a ticket (UNIQUE show_id, seat_id);"
                            + " refunded", now);
                }
                issued.add(new Booking.Ticket(ticketId, seat, qr));
            }
            b.tickets.addAll(issued);
            ticketsIssued.addAndGet(issued.size());
            end(b, BookingStatus.CONFIRMED, null, now);
            return Next.DONE;
        }
    }

    private Next next(Booking b) {
        return switch (b.status) {
            case PENDING_PAYMENT -> Next.PAY;
            case PAID -> Next.CONFIRM;
            case CANCELLING -> b.cancelStep;
            default -> Next.DONE;
        };
    }

    private static String ticketId(Booking b, String seat) {
        return b.id + "-" + seat;
    }

    private void end(Booking b, BookingStatus s, String reason, long now) {
        b.status = s;
        b.reason = reason;
        b.endedAt = now;
        (b.cancelledByCustomer ? cancelled : ended.get(s)).incrementAndGet();
        unfinished.remove(b.id);
        b.log(now, s + (reason == null ? " with " + b.tickets.size() + " tickets" : ": " + reason));
    }

    /**
     * Runs the remaining steps back to back (the HTTP service: the fake provider answers at once).
     *
     * @param b     booking
     * @param clock microseconds
     * @return the booking, in a final state
     */
    public Booking runToEnd(Booking b, LongSupplier clock) {
        Next n;
        synchronized (b) {
            n = next(b);
        }
        while (n != Next.DONE) {
            n = switch (n) {
                case PAY -> pay(b, clock.getAsLong());
                case CONFIRM -> confirm(b, clock.getAsLong());
                case ISSUE -> issue(b, clock.getAsLong());
                case REVOKE -> revoke(b, clock.getAsLong());
                case REFUND -> refund(b, clock.getAsLong());
                case FREE -> free(b, clock.getAsLong());
                default -> Next.DONE;
            };
        }
        return b;
    }

    /**
     * Finishes bookings and cancels that stopped halfway, for example because the ticket
     * signer did not answer: the customer has paid and must get the tickets (or the refund)
     * even if the client never asks again. Every step is safe to repeat, so a booking whose request is
     * only slow is not harmed.
     *
     * @param idleMicros only bookings whose last step is at least this long ago
     * @param clock      microseconds
     * @return bookings that reached a final state now
     */
    public int recover(long idleMicros, LongSupplier clock) {
        int n = 0;
        for (Booking b : unfinished.values()) {
            if (clock.getAsLong() - b.lastStepAt() < idleMicros) {
                continue;
            }
            try {
                runToEnd(b, clock);
                n++;
            } catch (RuntimeException e) {
                b.touch(clock.getAsLong()); // still broken: try again after another idle time
            }
        }
        return n;
    }

    /**
     * Cancels a confirmed booking: revokes its tickets, refunds it and puts its seats back on
     * sale. A repeat, also of a cancel that broke off halfway, carries it on to the end and
     * returns the same tickets. Counted on its own, not with the refunds after lost seats,
     * which are a sign of trouble.
     *
     * @param bookingId booking
     * @param now       microseconds
     * @return revoked ticket ids
     * @throws IllegalStateException when the booking was never confirmed, or one of its
     *                               tickets has been used at a gate
     */
    public List<String> cancel(String bookingId, long now) {
        startCancel(bookingId, now);
        return runToEnd(byId.get(bookingId), () -> now).tickets().stream().map(Booking.Ticket::ticketId).toList();
    }

    /**
     * The first step of {@link #cancel}: writes down that the booking is being cancelled.
     *
     * @param bookingId booking
     * @param now       microseconds
     * @return the next step ({@link Next#DONE} when it is cancelled already)
     */
    public Next startCancel(String bookingId, long now) {
        Booking b = byId.get(bookingId);
        if (b == null) {
            throw new NoSuchElementException("no booking " + bookingId);
        }
        synchronized (b) {
            if (b.cancelledByCustomer) {
                return next(b);
            }
            if (b.status != BookingStatus.CONFIRMED) {
                throw new IllegalStateException("only a confirmed booking can be cancelled");
            }
            if (b.usedAtGate) {
                throw new IllegalStateException("a ticket of this booking has been used at the gate");
            }
            b.cancelledByCustomer = true;
            return takeBack(b, "cancelled by the user; tickets revoked "
                    + b.tickets.stream().map(Booking.Ticket::ticketId).toList(), now);
        }
    }

    /** From here on the booking can only go forward to REFUNDED. Caller holds the booking's monitor. */
    private Next takeBack(Booking b, String reason, long now) {
        b.status = BookingStatus.CANCELLING;
        b.reason = reason;
        unfinished.put(b.id, b);
        b.log(now, b.status + ": revoke the tickets, refund, free the seats");
        return b.cancelStep = Next.REVOKE;
    }

    private static boolean at(Booking b, Next step) {
        return b.status == BookingStatus.CANCELLING && b.cancelStep == step;
    }

    /**
     * Cancelling, step 1: the tickets are worth nothing from here on.
     *
     * @param b   booking
     * @param now microseconds
     * @return the next step
     */
    public Next revoke(Booking b, long now) {
        synchronized (b) {
            if (!at(b, Next.REVOKE)) {
                return next(b);
            }
            holds.db().revokeTickets(b.seatIds.stream().map(s -> ticketId(b, s)).toList(), now);
            b.log(now, "tickets revoked");
            return b.cancelStep = Next.REFUND;
        }
    }

    /**
     * Cancelling, step 2: the money goes back, once (the refund's key is the booking id).
     *
     * @param b   booking
     * @param now microseconds
     * @return the next step
     */
    public Next refund(Booking b, long now) {
        synchronized (b) {
            if (!at(b, Next.REFUND)) {
                return next(b);
            }
            gateway.refund(b.id);
            b.log(now, "payment refunded");
            return b.cancelStep = Next.FREE;
        }
    }

    /**
     * Cancelling, last step: the seats go back on sale, if they are still this booking's.
     *
     * @param b   booking
     * @param now microseconds
     * @return {@link Next#DONE}
     */
    public Next free(Booking b, long now) {
        synchronized (b) {
            if (!at(b, Next.FREE)) {
                return next(b);
            }
            holds.free(b.showId, b.seatIds, b.id, b.seatVersions, now);
            b.log(now, "seats " + b.seatIds + " back on sale");
            end(b, BookingStatus.REFUNDED, b.reason, now);
            return Next.DONE;
        }
    }

    /**
     * The gates report what they have admitted. A booking with a used ticket can no longer be
     * cancelled. For a booking cancelled before the report came in it is too late: its tickets
     * stay revoked.
     *
     * @param ticketIds admitted tickets
     */
    public void recordAdmissions(Collection<String> ticketIds) {
        for (String id : ticketIds) {
            InventoryDb.TicketRow t = holds.db().ticket(id);
            Booking b = t == null ? null : byId.get(t.bookingId());
            if (b != null) {
                synchronized (b) {
                    b.usedAtGate = true;
                }
            }
        }
    }

    /** @return every revoked ticket id */
    public Set<String> revokedTickets() {
        return holds.db().revokedTickets();
    }

    /**
     * @param id booking id
     * @return the booking, or null
     */
    public Booking find(String id) {
        return byId.get(id);
    }

    /** @return every booking, by id order of creation */
    public List<Booking> all() {
        List<Booking> out = new ArrayList<>(byId.values());
        out.sort((a, c) -> Long.compare(Long.parseLong(a.id.substring(3)), Long.parseLong(c.id.substring(3))));
        return out;
    }

    /** @return bookings shard name to number of bookings in it */
    public Map<String, Integer> bookingsPerShard() {
        Map<String, Integer> out = new TreeMap<>();
        shards.forEach((k, v) -> out.put(k, v.size()));
        return out;
    }

    /** @return counter name to value */
    public Map<String, Long> counters() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("started", (long) byId.size());
        m.put("replays", replays.get());
        m.put("payment_retries", paymentRetries.get());
        m.put("tickets_issued", ticketsIssued.get());
        for (BookingStatus s : BookingStatus.values()) {
            if (s.terminal()) {
                m.put("ended_" + s.name().toLowerCase(java.util.Locale.ROOT), ended.get(s).get());
            }
        }
        m.put("cancelled", cancelled.get());
        m.put("seats_freed", holds.seatsFreed());
        return m;
    }

    /**
     * The audit: the invariants a ticketing platform must never break.
     *
     * @return the report
     */
    public Audit audit() {
        InventoryDb db = holds.db();
        int confirmedWithoutTickets = 0;
        int paidNotConfirmed = 0;
        int inFlight = 0;
        int seatsStuck = 0;
        for (Booking b : all()) {
            synchronized (b) {
                if (!b.status.terminal()) {
                    inFlight++;
                    continue;
                }
                if (b.status == BookingStatus.CONFIRMED
                        && (b.tickets.size() != b.seatIds.size() || db.tickets(b.id).size() != b.seatIds.size())) {
                    confirmedWithoutTickets++;
                }
                if (b.status != BookingStatus.CONFIRMED && gateway.charged(b.id)) {
                    paidNotConfirmed++;
                }
                if (b.status != BookingStatus.CONFIRMED) {
                    Screen screen = catalog.screenOf(b.showId);
                    for (String seat : b.seatIds) {
                        InventoryDb.Sale s = db.sale(b.showId, screen.seat(seat).index());
                        seatsStuck += s != null && s.bookingId().equals(b.id) ? 1 : 0;
                    }
                }
            }
        }
        return new Audit(byId.size(), inFlight, db.seatsWithTwoTickets().size(), confirmedWithoutTickets,
                paidNotConfirmed, gateway.chargedTwice().size(), seatsStuck);
    }

    /**
     * The invariants. Every count except {@code bookings} and {@code inFlight} must be 0.
     *
     * @param bookings                bookings started
     * @param inFlight                bookings not in a final state yet
     * @param seatsSoldTwice          seats with two valid tickets
     * @param confirmedWithoutTickets confirmed bookings missing a ticket
     * @param paidNotConfirmed        bookings that ended unconfirmed but kept the money
     * @param chargedTwice            bookings charged twice
     * @param seatsStuck              seats still sold to a booking that ended without them
     */
    public record Audit(int bookings, int inFlight, int seatsSoldTwice, int confirmedWithoutTickets,
                        int paidNotConfirmed, int chargedTwice, int seatsStuck) {

        /** @return true when no invariant is broken */
        public boolean ok() {
            return seatsSoldTwice == 0 && confirmedWithoutTickets == 0 && paidNotConfirmed == 0 && chargedTwice == 0
                    && seatsStuck == 0;
        }
    }
}
