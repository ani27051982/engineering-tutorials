package com.tutorials.ridesharing.outbox;

import com.tutorials.ridesharing.trip.TripStatus;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * The durable store of the trip service: trips, processed event ids and the outbox, all in
 * one database so one transaction can change all three.
 *
 * <p>It stands in for a relational database (PostgreSQL, MySQL, Spanner). {@link #transaction}
 * runs the work against a private copy of the changes and commits them all at once when the
 * work returns, or none of them when it throws: the "A" of ACID, which is the whole point of
 * the transactional outbox. A {@link SimulatedCrash} thrown inside the work therefore leaves
 * the database exactly as it was before.
 *
 * @author Animesh Kumar Dubey
 */
public final class TripDatabase {

    /**
     * One trip row.
     *
     * @param tripId    the trip
     * @param status    its state
     * @param version   incremented by every change (optimistic concurrency)
     * @param driverId  its driver, if any
     * @param fareCents the fare charged on completion
     */
    public record TripRow(String tripId, TripStatus status, long version, String driverId, long fareCents) {
    }

    /**
     * One outbox row: a message the trip service owes another service.
     *
     * @param id             position in the outbox
     * @param tripId         the trip
     * @param idempotencyKey the key the payment call must carry
     * @param amountCents    the amount to charge
     * @param sent           true once the relay got an answer from the payment service
     */
    public record OutboxRow(long id, String tripId, String idempotencyKey, long amountCents, boolean sent) {
    }

    /** The writes of one transaction, applied only on commit. */
    public final class Tx {
        private final Map<String, TripRow> trips = new HashMap<>();
        private final Set<String> events = new HashSet<>();
        private final List<OutboxRow> outbox = new ArrayList<>();

        private Tx() {
        }

        /**
         * @param tripId a trip
         * @return its row as this transaction sees it
         */
        public Optional<TripRow> trip(String tripId) {
            TripRow mine = trips.get(tripId);
            return Optional.ofNullable(mine != null ? mine : TripDatabase.this.trips.get(tripId));
        }

        /**
         * Writes a trip row; the version must be one above the stored one.
         *
         * @param row the new row
         */
        public void putTrip(TripRow row) {
            long stored = trip(row.tripId()).map(TripRow::version).orElse(0L);
            if (row.version() != stored + 1) {
                throw new IllegalStateException("version conflict on " + row.tripId());
            }
            trips.put(row.tripId(), row);
        }

        /**
         * @param eventId an event id
         * @return true if a committed transaction (or this one) already processed it
         */
        public boolean seen(String eventId) {
            return events.contains(eventId) || TripDatabase.this.events.contains(eventId);
        }

        /**
         * Records an event id as processed.
         *
         * @param eventId the id
         */
        public void markSeen(String eventId) {
            events.add(eventId);
        }

        /**
         * Adds an outbox row.
         *
         * @param tripId         the trip
         * @param idempotencyKey the payment call's key
         * @param amountCents    the amount
         */
        public void addOutbox(String tripId, String idempotencyKey, long amountCents) {
            outbox.add(new OutboxRow(TripDatabase.this.outbox.size() + outbox.size() + 1L, tripId, idempotencyKey,
                    amountCents, false));
        }
    }

    private final Map<String, TripRow> trips = new TreeMap<>();
    private final Set<String> events = new HashSet<>();
    private final List<OutboxRow> outbox = new ArrayList<>();
    private long commits;

    /**
     * Runs work in one all-or-nothing transaction.
     *
     * @param work the work
     * @param <T>  its result
     * @return the work's result, after its writes are committed
     */
    public synchronized <T> T transaction(Function<Tx, T> work) {
        Tx tx = new Tx();
        T result = work.apply(tx); // throws: nothing below runs, nothing is written
        trips.putAll(tx.trips);
        events.addAll(tx.events);
        outbox.addAll(tx.outbox);
        commits++;
        return result;
    }

    /**
     * @param tripId a trip
     * @return its committed row
     */
    public synchronized Optional<TripRow> trip(String tripId) {
        return Optional.ofNullable(trips.get(tripId));
    }

    /** @return outbox rows not yet sent, oldest first */
    public synchronized List<OutboxRow> unsent() {
        return outbox.stream().filter(r -> !r.sent()).toList();
    }

    /** @return every outbox row */
    public synchronized List<OutboxRow> outbox() {
        return List.copyOf(outbox);
    }

    /**
     * Marks an outbox row as sent.
     *
     * @param id the row id
     */
    public synchronized void markSent(long id) {
        for (int i = 0; i < outbox.size(); i++) {
            OutboxRow r = outbox.get(i);
            if (r.id() == id) {
                outbox.set(i, new OutboxRow(r.id(), r.tripId(), r.idempotencyKey(), r.amountCents(), true));
            }
        }
    }

    /** @return committed transactions */
    public synchronized long commits() {
        return commits;
    }
}
