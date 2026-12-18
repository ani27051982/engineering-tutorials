// Author: Animesh Kumar Dubey
package com.tutorials.tickets.inventory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The durable inventory: which booking bought each seat of each show, and the tickets
 * issued for them. This is the source of truth for SOLD; the hold service only mirrors it.
 *
 * <p>Two tables, written in one database per show partition:
 * <pre>
 * show_seats (show_id K, seat_id K, status, booking_id, user_id, version)
 * tickets    (ticket_id K, booking_id I, show_id, seat_id, UNIQUE (show_id, seat_id))
 * </pre>
 * A sale is a conditional write, {@code UPDATE show_seats SET status = 'SOLD', booking_id = ?
 * WHERE show_id = ? AND seat_id IN (...) AND status = 'AVAILABLE'}, which must change every
 * row or none; the unique key on {@code tickets} is the last line of defence against a seat
 * sold twice.
 *
 * <p>The primary has one replica. With {@link Replication#SYNC} a write commits on both
 * (one more round trip); with {@link Replication#ASYNC} the replica applies writes
 * {@code lagMicros} later, so a failover loses the writes of the last lag window, and a
 * seat whose sale was lost can be sold again. Both switches that make a double sale
 * possible ({@link #conditionalWrites}, {@link #uniqueTickets}) exist only so the bug
 * regressions can show it; they are on by default.
 *
 * <p>Thread-safe: every method is synchronized.
 *
 * @author Animesh Kumar Dubey
 */
public final class InventoryDb {

    /** How the replica keeps up. */
    public enum Replication {
        /** Commit waits for the replica: no loss on failover. */
        SYNC,
        /** Replica applies writes after a lag: the last lag window is lost on failover. */
        ASYNC
    }

    /**
     * One sold seat.
     *
     * @param bookingId the booking that bought it
     * @param userId    the buyer
     */
    public record Sale(String bookingId, String userId) {
    }

    /**
     * One issued ticket row.
     *
     * @param ticketId  ticket id
     * @param bookingId booking
     * @param showId    show
     * @param seatIndex seat
     */
    public record TicketRow(String ticketId, String bookingId, String showId, int seatIndex) {
    }

    private record Write(long at, String showId, int capacity, int[] seats, Sale sale, TicketRow ticket) {
    }

    private static final class State {
        final Map<String, Sale[]> seats = new TreeMap<>();
        final Map<String, List<TicketRow>> ticketsBySeat = new HashMap<>();
        final Map<String, List<TicketRow>> ticketsByBooking = new HashMap<>();
        long writes;

        Sale[] show(String showId, int capacity) {
            return seats.computeIfAbsent(showId, k -> new Sale[capacity]);
        }

        void apply(Write w) {
            writes++;
            if (w.ticket != null) {
                ticketsBySeat.computeIfAbsent(w.ticket.showId() + "|" + w.ticket.seatIndex(), k -> new ArrayList<>())
                        .add(w.ticket);
                ticketsByBooking.computeIfAbsent(w.ticket.bookingId(), k -> new ArrayList<>()).add(w.ticket);
            } else {
                Sale[] s = show(w.showId, w.capacity);
                for (int i : w.seats) {
                    s[i] = w.sale;
                }
            }
        }
    }

    private final Replication replication;
    private final long lagMicros;
    private State primary = new State();
    private State replica = new State();
    private final Deque<Write> inFlight = new ArrayDeque<>();
    private long failovers;
    private long lostOnFailover;
    private long conflicts;

    /** Conditional sale (status must be AVAILABLE). Off only in the bug regressions. */
    public boolean conditionalWrites = true;
    /** UNIQUE (show_id, seat_id) on tickets. Off only in the bug regressions. */
    public boolean uniqueTickets = true;

    /**
     * @param replication how the replica keeps up
     * @param lagMicros   replica lag for {@link Replication#ASYNC}
     */
    public InventoryDb(Replication replication, long lagMicros) {
        this.replication = replication;
        this.lagMicros = lagMicros;
    }

    /** @return a database with a synchronous replica */
    public static InventoryDb sync() {
        return new InventoryDb(Replication.SYNC, 0);
    }

    private void commit(Write w, long now) {
        primary.apply(w);
        if (replication == Replication.SYNC) {
            replica.apply(w);
        } else {
            inFlight.addLast(w);
        }
        catchUp(now);
    }

    private void catchUp(long now) {
        while (!inFlight.isEmpty() && inFlight.peekFirst().at + lagMicros <= now) {
            replica.apply(inFlight.pollFirst());
        }
    }

    /**
     * Sells seats to a booking: all of them or none.
     *
     * @param showId    show
     * @param capacity  seats in the show's screen
     * @param seats     seat indexes
     * @param bookingId booking
     * @param userId    buyer
     * @param now       commit time, microseconds
     * @return -1 on success, else the index of a seat that was already sold (nothing written)
     */
    public synchronized int markSold(String showId, int capacity, int[] seats, String bookingId, String userId,
                                     long now) {
        catchUp(now);
        Sale[] s = primary.show(showId, capacity);
        if (conditionalWrites) {
            for (int i : seats) {
                if (s[i] != null && !s[i].bookingId().equals(bookingId)) {
                    conflicts++;
                    return i;
                }
            }
        }
        commit(new Write(now, showId, capacity, seats.clone(), new Sale(bookingId, userId), null), now);
        return -1;
    }

    /**
     * Inserts a ticket row.
     *
     * @param t   the ticket
     * @param now commit time
     * @return false on a unique-key violation (another ticket already exists for the seat)
     */
    public synchronized boolean insertTicket(TicketRow t, long now) {
        catchUp(now);
        List<TicketRow> existing = primary.ticketsBySeat.getOrDefault(t.showId() + "|" + t.seatIndex(), List.of());
        for (TicketRow e : existing) {
            if (e.ticketId().equals(t.ticketId())) {
                return true; // idempotent re-insert of the same ticket
            }
        }
        if (uniqueTickets && !existing.isEmpty()) {
            conflicts++;
            return false;
        }
        commit(new Write(now, t.showId(), 0, null, null, t), now);
        return true;
    }

    /**
     * @param showId    show
     * @param seatIndex seat
     * @return who bought it, or null
     */
    public synchronized Sale sale(String showId, int seatIndex) {
        Sale[] s = primary.seats.get(showId);
        return s == null ? null : s[seatIndex];
    }

    /**
     * @param showId show
     * @return indexes of every sold seat of the show, ascending
     */
    public synchronized List<Integer> soldSeats(String showId) {
        List<Integer> out = new ArrayList<>();
        Sale[] s = primary.seats.get(showId);
        if (s != null) {
            for (int i = 0; i < s.length; i++) {
                if (s[i] != null) {
                    out.add(i);
                }
            }
        }
        return out;
    }

    /**
     * @param showId show
     * @return seats sold
     */
    public synchronized int soldCount(String showId) {
        return soldSeats(showId).size();
    }

    /**
     * @param bookingId booking
     * @return its ticket rows (empty when none)
     */
    public synchronized List<TicketRow> tickets(String bookingId) {
        return List.copyOf(primary.ticketsByBooking.getOrDefault(bookingId, List.of()));
    }

    /**
     * The double-sale audit: seats that have more than one ticket.
     *
     * @return "showId|seat" keys with two or more tickets
     */
    public synchronized List<String> seatsWithTwoTickets() {
        List<String> out = new ArrayList<>();
        primary.ticketsBySeat.forEach((k, v) -> {
            if (v.size() > 1) {
                out.add(k);
            }
        });
        out.sort(String::compareTo);
        return out;
    }

    /** @return ticket rows in the primary */
    public synchronized int ticketCount() {
        int n = 0;
        for (List<TicketRow> l : primary.ticketsBySeat.values()) {
            n += l.size();
        }
        return n;
    }

    /**
     * The primary dies and the replica is promoted. With an asynchronous replica the
     * writes of the last lag window never reached it and are gone.
     *
     * @param now when, microseconds
     * @return writes lost
     */
    public synchronized int failover(long now) {
        catchUp(now);
        int lost = inFlight.size();
        inFlight.clear();
        primary = replica;
        replica = new State();
        // The new replica starts as a copy of the new primary (a base backup).
        for (Map.Entry<String, Sale[]> e : primary.seats.entrySet()) {
            replica.seats.put(e.getKey(), e.getValue().clone());
        }
        primary.ticketsBySeat.forEach((k, v) -> replica.ticketsBySeat.put(k, new ArrayList<>(v)));
        primary.ticketsByBooking.forEach((k, v) -> replica.ticketsByBooking.put(k, new ArrayList<>(v)));
        failovers++;
        lostOnFailover += lost;
        return lost;
    }

    /** @return the replication mode */
    public Replication replication() {
        return replication;
    }

    /** @return failovers so far */
    public synchronized long failovers() {
        return failovers;
    }

    /** @return writes lost in failovers so far */
    public synchronized long lostOnFailover() {
        return lostOnFailover;
    }

    /** @return conditional writes and ticket inserts refused so far */
    public synchronized long conflicts() {
        return conflicts;
    }

    /** @return writes committed on the primary */
    public synchronized long writes() {
        return primary.writes;
    }
}
