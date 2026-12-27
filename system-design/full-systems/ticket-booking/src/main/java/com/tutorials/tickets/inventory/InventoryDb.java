// Author: Animesh Kumar Dubey
package com.tutorials.tickets.inventory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The durable inventory: which booking bought each seat of each show, and the tickets
 * issued for them. This is the source of truth for SOLD; the hold service only mirrors it.
 *
 * <p>Two tables of a regional database, both keyed by show:
 * <pre>
 * show_seats (show_id K, seat_id K, status, booking_id, user_id, version)
 * tickets    (ticket_id K, booking_id I, show_id, seat_id, revoked,
 *             UNIQUE (show_id, seat_id) WHERE NOT revoked)
 * </pre>
 * A sale is a conditional write, {@code UPDATE show_seats SET status = 'SOLD', booking_id = ?,
 * version = version + 1 WHERE show_id = ? AND seat_id IN (...) AND status = 'FREE'}, which must
 * change every row or none; the unique key on {@code tickets} is the last line of defence
 * against a seat sold twice. A cancelled booking gives its seats back with the same kind of
 * write, {@code SET status = 'FREE' ... WHERE status = 'SOLD' AND booking_id = ? AND version = ?}:
 * a cancel that comes late, or twice, cannot free a seat that somebody else has bought since.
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

    /** One commit: a ticket row, a list of revoked tickets, or seats sold ({@code sale}) or freed (no sale). */
    private record Write(long at, String showId, int capacity, int[] seats, Sale sale, TicketRow ticket,
                         List<String> revoke) {
    }

    private static final class State {
        final Map<String, Sale[]> seats = new TreeMap<>();
        /** The {@code version} column of every seat row: one more with every sale and every cancel. */
        final Map<String, long[]> versions = new HashMap<>();
        final Map<String, List<TicketRow>> ticketsBySeat = new HashMap<>();
        final Map<String, List<TicketRow>> ticketsByBooking = new HashMap<>();
        final Map<String, TicketRow> ticketsById = new HashMap<>();
        /** Ids of the tickets whose {@code revoked} column is set. */
        final Set<String> revoked = new HashSet<>();
        long writes;

        Sale[] show(String showId, int capacity) {
            return seats.computeIfAbsent(showId, k -> new Sale[capacity]);
        }

        long[] versions(String showId, int capacity) {
            return versions.computeIfAbsent(showId, k -> new long[capacity]);
        }

        List<TicketRow> valid(List<TicketRow> rows) {
            return rows == null ? List.of() : rows.stream().filter(t -> !revoked.contains(t.ticketId())).toList();
        }

        void apply(Write w) {
            writes++;
            if (w.revoke != null) {
                revoked.addAll(w.revoke);
            } else if (w.ticket != null) {
                ticketsById.put(w.ticket.ticketId(), w.ticket);
                ticketsBySeat.computeIfAbsent(w.ticket.showId() + "|" + w.ticket.seatIndex(), k -> new ArrayList<>())
                        .add(w.ticket);
                ticketsByBooking.computeIfAbsent(w.ticket.bookingId(), k -> new ArrayList<>()).add(w.ticket);
            } else {
                Sale[] s = show(w.showId, w.capacity);
                long[] v = versions(w.showId, w.capacity);
                for (int i : w.seats) {
                    s[i] = w.sale;
                    v[i]++;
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

    /** Conditional sale (status must be FREE). Off only in the bug regressions. */
    public boolean conditionalWrites = true;
    /** UNIQUE (show_id, seat_id) on the tickets that are not revoked. Off only in the bug regressions. */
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
     * Sells seats to a booking: all of them or none. Seats that are all sold to this booking
     * already stay as they are.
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
            boolean mine = true;
            for (int i : seats) {
                if (s[i] != null && !s[i].bookingId().equals(bookingId)) {
                    conflicts++;
                    return i;
                }
                mine &= s[i] != null;
            }
            if (mine) {
                return -1;
            }
        }
        commit(new Write(now, showId, capacity, seats.clone(), new Sale(bookingId, userId), null, null), now);
        return -1;
    }

    /**
     * Puts the seats of a cancelled booking back on sale: each seat only if it is still sold
     * to this booking and its row still has the version the sale left behind. A repeat finds
     * nothing to do.
     *
     * @param showId    show
     * @param seats     seat indexes
     * @param bookingId the cancelled booking
     * @param versions  the row versions of its sale, in the order of {@code seats}
     * @param now       commit time, microseconds
     * @return seats freed by this call
     */
    public synchronized int freeSold(String showId, int[] seats, String bookingId, List<Long> versions, long now) {
        catchUp(now);
        Sale[] s = primary.seats.get(showId);
        if (s == null) {
            return 0;
        }
        long[] v = primary.versions(showId, s.length);
        int[] mine = java.util.stream.IntStream.range(0, seats.length).filter(k -> s[seats[k]] != null
                && s[seats[k]].bookingId().equals(bookingId) && v[seats[k]] == versions.get(k))
                .map(k -> seats[k]).toArray();
        if (mine.length > 0) {
            commit(new Write(now, showId, s.length, mine, null, null, null), now);
        }
        return mine.length;
    }

    /**
     * @param showId show
     * @param seats  seat indexes
     * @return the version of each seat's row
     */
    public synchronized List<Long> versions(String showId, int[] seats) {
        List<Long> out = new ArrayList<>();
        long[] v = primary.versions.get(showId);
        for (int i : seats) {
            out.add(v == null ? 0 : v[i]);
        }
        return out;
    }

    /**
     * Inserts a ticket row.
     *
     * @param t   the ticket
     * @param now commit time
     * @return false on a unique-key violation (the seat already has a ticket that is not
     *         revoked), or when this very ticket has been revoked
     */
    public synchronized boolean insertTicket(TicketRow t, long now) {
        catchUp(now);
        if (primary.revoked.contains(t.ticketId())) {
            return false; // revoked is for good
        }
        if (primary.ticketsById.containsKey(t.ticketId())) {
            return true; // idempotent re-insert of the same ticket
        }
        if (uniqueTickets && !primary.valid(primary.ticketsBySeat.get(t.showId() + "|" + t.seatIndex())).isEmpty()) {
            conflicts++;
            return false;
        }
        commit(new Write(now, t.showId(), 0, null, null, t, null), now);
        return true;
    }

    /**
     * Marks tickets as revoked, for good. From here on the unique key lets another ticket take
     * their seats, and every gate that syncs refuses them. Safe to repeat.
     *
     * @param ticketIds tickets
     * @param now       commit time
     */
    public synchronized void revokeTickets(List<String> ticketIds, long now) {
        catchUp(now);
        if (!primary.revoked.containsAll(ticketIds)) {
            commit(new Write(now, null, 0, null, null, null, List.copyOf(ticketIds)), now);
        }
    }

    /** @return ids of every revoked ticket: the list the gates download */
    public synchronized Set<String> revokedTickets() {
        return new HashSet<>(primary.revoked);
    }

    /**
     * @param ticketId ticket
     * @return its row, revoked or not, or null
     */
    public synchronized TicketRow ticket(String ticketId) {
        return primary.ticketsById.get(ticketId);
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
     * @return its valid (not revoked) ticket rows, empty when none
     */
    public synchronized List<TicketRow> tickets(String bookingId) {
        return primary.valid(primary.ticketsByBooking.get(bookingId));
    }

    /**
     * The double-sale audit: seats that have more than one valid ticket. Revoked tickets do
     * not count: a cancelled seat may be sold again.
     *
     * @return "showId|seat" keys with two or more valid tickets
     */
    public synchronized List<String> seatsWithTwoTickets() {
        List<String> out = new ArrayList<>();
        primary.ticketsBySeat.forEach((k, v) -> {
            if (v.size() > 1 && primary.valid(v).size() > 1) {
                out.add(k);
            }
        });
        out.sort(String::compareTo);
        return out;
    }

    /** @return seats sold right now, over every show */
    public synchronized int soldTotal() {
        int n = 0;
        for (Sale[] s : primary.seats.values()) {
            for (Sale x : s) {
                n += x == null ? 0 : 1;
            }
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
        primary.versions.forEach((k, v) -> replica.versions.put(k, v.clone()));
        replica.ticketsById.putAll(primary.ticketsById);
        replica.revoked.addAll(primary.revoked);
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
