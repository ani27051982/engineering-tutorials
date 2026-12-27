package com.tutorials.parking.ticket;

/**
 * State pattern for the ticket lifecycle. Each state is an immutable value that knows which
 * events it accepts and what the next state is; anything else throws
 * {@link IllegalTransitionException}. {@link Ticket} swaps states with compare-and-set, so two
 * gates racing to exit the same ticket cannot both win.
 *
 * <pre>
 *   ISSUED --pay--> PAYING --ok--> PAID --exit--> EXITED   (an exit gate does "ok" and "exit" in one step)
 *     |               |  \--declined--> (back to where it came from)
 *     |--lost--> LOST |
 *     |            \--pay--> PAYING
 *     |--exit (nothing due, e.g. within the grace period)--> EXITED
 *     |--void (cancelled by hand; no code of this lesson does it)--> VOIDED
 *   PAID --pay (overstay top-up)--> PAYING
 * </pre>
 *
 * @author Animesh Kumar Dubey
 */
public sealed interface TicketState permits TicketState.Issued, TicketState.Paying, TicketState.Paid,
        TicketState.Lost, TicketState.Exited, TicketState.Voided {

    /** @return upper-case name */
    String name();

    /** @return true while the ticket's car is in the garage */
    default boolean active() {
        return true;
    }

    /**
     * A payment starts. Only one payment per ticket may be in flight.
     *
     * @param intentKey the payment's idempotency key at the provider
     * @param by        the request (its idempotency key) that started it
     * @return the next state
     */
    default TicketState startPayment(String intentKey, String by) {
        throw notAllowed("pay");
    }

    /**
     * @param atMillis the moment the confirmed amount pays up to
     * @return the next state
     */
    default TicketState paymentSucceeded(long atMillis) {
        throw notAllowed("confirm a payment");
    }

    /** @return the state before the payment started */
    default TicketState paymentFailed() {
        throw notAllowed("fail a payment");
    }

    /**
     * The car leaves.
     *
     * @param atMillis  when
     * @param gate      exit gate
     * @param dueMinor  what is still owed now (must be 0, except for a deferred exit)
     * @param deferred  exit allowed with the amount billed later (payment provider down)
     * @return the next state
     */
    default TicketState exit(long atMillis, String gate, long dueMinor, boolean deferred) {
        throw notAllowed("exit");
    }

    /** @return the next state after the driver reports the ticket lost */
    default TicketState reportLost() {
        throw notAllowed("report lost");
    }

    /**
     * @param reason why (for example "duplicate of s1-T000042")
     * @return the next state
     */
    default TicketState voidTicket(String reason) {
        throw notAllowed("void");
    }

    private IllegalTransitionException notAllowed(String what) {
        return new IllegalTransitionException("NOT_ALLOWED", "cannot " + what + " a " + name() + " ticket");
    }

    /** In the garage, nothing paid yet. */
    record Issued() implements TicketState {
        @Override
        public String name() {
            return "ISSUED";
        }

        @Override
        public TicketState startPayment(String intentKey, String by) {
            return new Paying(intentKey, by, this);
        }

        @Override
        public TicketState exit(long atMillis, String gate, long dueMinor, boolean deferred) {
            if (dueMinor > 0 && !deferred) {
                throw new IllegalTransitionException("PAYMENT_REQUIRED", "pay " + dueMinor + " first");
            }
            return new Exited(atMillis, gate, deferred ? dueMinor : 0);
        }

        @Override
        public TicketState reportLost() {
            return new Lost();
        }

        @Override
        public TicketState voidTicket(String reason) {
            return new Voided(reason);
        }
    }

    /**
     * A charge is in flight at the provider; its outcome may still be unknown (timeout).
     *
     * @param intentKey provider idempotency key; a retry must reuse it
     * @param by        idempotency key of the request that started it
     * @param before    state to return to if the payment is declined
     * @param pricedAtMillis the moment the amount pays up to; it stays fixed with the key
     * @param amountMinor    what the provider is asked for under this key, or 0 while the
     *                       request has the slot but has not priced the stay yet. Every retry
     *                       and every takeover sends the same key with the same amount, because
     *                       the provider answers a known key with the first charge
     * @param kWh            charging energy the amount includes
     */
    record Paying(String intentKey, String by, TicketState before, long pricedAtMillis, long amountMinor, double kWh)
            implements TicketState {

        /**
         * The payment slot was taken; the stay is not priced yet.
         *
         * @param intentKey provider key
         * @param by        request
         * @param before    state before
         */
        public Paying(String intentKey, String by, TicketState before) {
            this(intentKey, by, before, 0, 0, 0);
        }

        /**
         * @param atMillis priced up to
         * @param amount   amount due
         * @param energy   energy included
         * @return the same payment with its amount fixed
         */
        public Paying priced(long atMillis, long amount, double energy) {
            return new Paying(intentKey, by, before, atMillis, amount, energy);
        }

        /**
         * The request that carries this payment on: the one that started it, retried, or another
         * one after it gave up. Always a new object, so that of two requests that try this at the
         * same moment only one wins the compare-and-set.
         *
         * @param requestKey the request
         * @return the same payment, owned by that request
         */
        public Paying continuedBy(String requestKey) {
            return new Paying(intentKey, requestKey, before, pricedAtMillis, amountMinor, kWh);
        }

        @Override
        public String name() {
            return "PAYING";
        }

        @Override
        public TicketState startPayment(String key, String requestKey) {
            if (by.equals(requestKey)) {
                return this; // the same request retried: resume with the same intent key
            }
            throw new IllegalTransitionException("PAYMENT_IN_PROGRESS",
                    "another gate or pay station is charging this ticket");
        }

        @Override
        public TicketState paymentSucceeded(long atMillis) {
            return new Paid(atMillis);
        }

        @Override
        public TicketState paymentFailed() {
            return before;
        }

        @Override
        public TicketState exit(long atMillis, String gate, long dueMinor, boolean deferred) {
            if (deferred) {
                return new Exited(atMillis, gate, dueMinor);
            }
            throw new IllegalTransitionException("PAYMENT_IN_PROGRESS", "a payment for this ticket is in flight");
        }
    }

    /**
     * Paid up to {@code paidAtMillis}; the driver has a short grace period to leave.
     *
     * @param paidAtMillis the moment the last payment was priced for
     */
    record Paid(long paidAtMillis) implements TicketState {
        @Override
        public String name() {
            return "PAID";
        }

        @Override
        public TicketState startPayment(String intentKey, String by) {
            return new Paying(intentKey, by, this);
        }

        @Override
        public TicketState exit(long atMillis, String gate, long dueMinor, boolean deferred) {
            if (dueMinor > 0 && !deferred) {
                throw new IllegalTransitionException("PAYMENT_REQUIRED", "overstayed: pay " + dueMinor + " more");
            }
            return new Exited(atMillis, gate, deferred ? dueMinor : 0);
        }
    }

    /** The driver lost the ticket: the lost-ticket tariff applies. */
    record Lost() implements TicketState {
        @Override
        public String name() {
            return "LOST";
        }

        @Override
        public TicketState startPayment(String intentKey, String by) {
            return new Paying(intentKey, by, this);
        }

        @Override
        public TicketState exit(long atMillis, String gate, long dueMinor, boolean deferred) {
            if (!deferred) {
                throw new IllegalTransitionException("PAYMENT_REQUIRED", "pay the lost-ticket fee first");
            }
            return new Exited(atMillis, gate, dueMinor);
        }
    }

    /**
     * Left the garage. Terminal.
     *
     * @param atMillis      when
     * @param gate          which exit gate
     * @param deferredMinor amount that was open when the car left (billed later), usually 0
     */
    record Exited(long atMillis, String gate, long deferredMinor) implements TicketState {
        @Override
        public String name() {
            return "EXITED";
        }

        @Override
        public boolean active() {
            return false;
        }

        @Override
        public TicketState exit(long at, String g, long dueMinor, boolean deferred) {
            throw new IllegalTransitionException("ALREADY_EXITED", "this ticket already exited at gate " + gate);
        }

        @Override
        public TicketState startPayment(String intentKey, String by) {
            throw new IllegalTransitionException("ALREADY_EXITED", "this ticket already exited at gate " + gate);
        }
    }

    /**
     * Cancelled (for example a ticket printed by mistake). Terminal. The reconciler does not need
     * it: an offline ticket that turns out to be a duplicate never becomes a ticket here.
     *
     * @param reason why
     */
    record Voided(String reason) implements TicketState {
        @Override
        public String name() {
            return "VOIDED";
        }

        @Override
        public boolean active() {
            return false;
        }

        @Override
        public TicketState exit(long at, String g, long dueMinor, boolean deferred) {
            throw new IllegalTransitionException("VOIDED", "ticket was voided: " + reason);
        }
    }
}
