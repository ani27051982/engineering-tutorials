package com.tutorials.ridesharing.outbox;

import com.tutorials.ridesharing.trip.TripStatus;

/**
 * The design the outbox replaces, kept to show its two failure modes (do not copy it).
 *
 * <p>"Commit, then call": the trip is committed as {@code COMPLETED}, then the service calls
 * the payment provider directly. If the process dies between the two, the charge is
 * <b>lost</b>: the retry of the event is a duplicate (the trip is already completed), so
 * nothing charges again. "Call, then commit" swaps the order: a crash after the charge leaves
 * the trip uncommitted, the retry charges <b>again</b>, and without an idempotency key the
 * rider pays twice. There is no order of two separate writes to two systems that survives a
 * crash between them; the outbox makes it one write.
 *
 * @author Animesh Kumar Dubey
 */
public final class NaiveTripCompletion {

    /** Where the process dies. */
    public enum Crash {
        /** No crash. */
        NONE,
        /** Commit-then-call: after the commit, before the payment call. */
        AFTER_COMMIT,
        /** Call-then-commit: after the payment call, before the commit. */
        AFTER_CHARGE
    }

    private final TripEventProcessor trips;
    private final PaymentGateway payments;
    private final boolean chargeFirst;

    /**
     * @param db          the store
     * @param payments    the payment service
     * @param chargeFirst true for call-then-commit, false for commit-then-call
     */
    public NaiveTripCompletion(TripDatabase db, PaymentGateway payments, boolean chargeFirst) {
        this.trips = new TripEventProcessor(db, false);
        this.payments = payments;
        this.chargeFirst = chargeFirst;
    }

    /**
     * Applies an event and charges on completion, with an optional crash.
     *
     * @param e     the event
     * @param crash where to die, if anywhere
     * @return the processor's result
     */
    public TripEventProcessor.Result apply(TripEvent e, Crash crash) {
        boolean completing = e.to() == TripStatus.COMPLETED;
        if (chargeFirst && completing) {
            // Only "is it in progress?" is checked before charging: a retry finds it still in progress.
            boolean inProgress = trips.db().trip(e.tripId()).map(r -> r.status() == TripStatus.IN_PROGRESS)
                    .orElse(false);
            if (inProgress) {
                payments.charge("charge-" + e.tripId(), e.tripId(), e.fareCents());
                if (crash == Crash.AFTER_CHARGE) {
                    throw new SimulatedCrash("after the charge, before the commit");
                }
            }
            return trips.apply(e);
        }
        TripEventProcessor.Result r = trips.apply(e);
        if (completing && r == TripEventProcessor.Result.APPLIED) {
            if (crash == Crash.AFTER_COMMIT) {
                throw new SimulatedCrash("after the commit, before the charge");
            }
            payments.charge("charge-" + e.tripId(), e.tripId(), e.fareCents());
        }
        return r;
    }
}
