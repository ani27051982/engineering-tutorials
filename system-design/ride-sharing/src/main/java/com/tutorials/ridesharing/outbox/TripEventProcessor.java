package com.tutorials.ridesharing.outbox;

import com.tutorials.ridesharing.trip.TripStateMachine;
import com.tutorials.ridesharing.trip.TripStatus;

/**
 * The durable trip state machine: every event is applied at most once, in one transaction
 * with its side effects.
 *
 * <p>{@link #apply} runs one database transaction that
 * <ol>
 *   <li>answers {@code DUPLICATE} if the event id was already processed (a retry after a
 *       timeout or a redelivery after a crash: the sender is told "done", nothing changes);</li>
 *   <li>answers {@code REJECTED} if the trip's state does not allow the move (a reordered
 *       event, such as "complete" arriving before "start", or a second "complete" with a new
 *       id); the event is not marked as seen, so it can succeed if it is redelivered after
 *       the missing one;</li>
 *   <li>otherwise writes the new trip row (version + 1), marks the event id as seen and, for
 *       {@code COMPLETED}, adds an <b>outbox row</b> asking for the charge, all in the same
 *       commit.</li>
 * </ol>
 * Because the state change and the outbox row commit together, there is no moment at which
 * the trip is completed but nobody remembers that the rider must pay. The payment call itself
 * happens later in {@link OutboxRelay}. With {@code writeOutbox = false} this is the first
 * half of the naive design ({@link NaiveTripCompletion}).
 *
 * @author Animesh Kumar Dubey
 */
public final class TripEventProcessor {

    /** What happened to an event. */
    public enum Result {
        /** The trip moved and the event is recorded. */
        APPLIED,
        /** Already processed: nothing changed, the sender may treat it as success. */
        DUPLICATE,
        /** The trip's state does not allow this move now. */
        REJECTED
    }

    private final TripDatabase db;
    private final boolean writeOutbox;

    /**
     * @param db the durable store
     */
    public TripEventProcessor(TripDatabase db) {
        this(db, true);
    }

    /**
     * @param db          the durable store
     * @param writeOutbox false to leave the charge to the caller (the naive design)
     */
    public TripEventProcessor(TripDatabase db, boolean writeOutbox) {
        this.db = db;
        this.writeOutbox = writeOutbox;
    }

    /**
     * Applies an event at most once.
     *
     * @param e the event
     * @return applied, duplicate or rejected
     */
    public Result apply(TripEvent e) {
        return db.transaction(tx -> {
            if (tx.seen(e.eventId())) {
                return Result.DUPLICATE;
            }
            var row = tx.trip(e.tripId());
            if (row.isEmpty()) {
                if (e.to() != TripStatus.REQUESTED) {
                    return Result.REJECTED;
                }
                tx.putTrip(new TripDatabase.TripRow(e.tripId(), TripStatus.REQUESTED, 1, null, 0));
            } else {
                TripDatabase.TripRow cur = row.get();
                if (!TripStateMachine.canMove(cur.status(), e.to())) {
                    return Result.REJECTED;
                }
                String driver = e.to() == TripStatus.MATCHED ? e.driverId()
                        : e.to() == TripStatus.REQUESTED ? null : cur.driverId();
                long fare = e.to() == TripStatus.COMPLETED ? e.fareCents() : cur.fareCents();
                tx.putTrip(new TripDatabase.TripRow(e.tripId(), e.to(), cur.version() + 1, driver, fare));
                if (e.to() == TripStatus.COMPLETED && writeOutbox) {
                    tx.addOutbox(e.tripId(), "charge-" + e.tripId(), e.fareCents());
                }
            }
            tx.markSeen(e.eventId());
            return Result.APPLIED;
        });
    }

    /** @return the database */
    public TripDatabase db() {
        return db;
    }
}
