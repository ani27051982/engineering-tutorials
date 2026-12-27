// Author: Animesh Kumar Dubey
package unit;

import static com.tutorials.tickets.examples.World.MIN;
import static com.tutorials.tickets.examples.World.SEC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.booking.Booking;
import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.booking.BookingService.Next;
import com.tutorials.tickets.booking.BookingStatus;
import com.tutorials.tickets.booking.PaymentGateway.Behavior;
import com.tutorials.tickets.examples.World;
import com.tutorials.tickets.flash.SeatMapCache;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.HoldService.Outcome;
import com.tutorials.tickets.inventory.InventoryDb;
import com.tutorials.tickets.inventory.SeatStatus;
import com.tutorials.tickets.service.TicketPlatform;
import com.tutorials.tickets.tickets.GateVerifier;
import com.tutorials.tickets.tickets.GateVerifier.Verdict;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Cancelling a booking: the order of its steps, a break after each of them, seats that go back
 * on sale, and the races against buyers, other cancels, the background job and the gate.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CancelTest {

    private static final String SHOW = "shw-mum-1";
    private static final List<String> SEATS = List.of("E7", "E8");

    private static Booking buy(World w, String user, List<String> seats, long at) {
        String h = w.holds.hold(SHOW, seats, user, at).token();
        Booking b = w.bookings.start(user, SHOW, h, "k-" + at, at).booking();
        return w.bookings.runToEnd(b, () -> at + SEC);
    }

    private static SeatStatus seat(World w, String seat, long now) {
        return w.holds.status(SHOW, w.catalog.screenOf(SHOW).seat(seat).index(), now);
    }

    private static GateVerifier gate(World w, String id) {
        return new GateVerifier(id, SHOW, Map.of("k1", w.signer.publicKey()));
    }

    @Test
    void aCancelRevokesRefundsAndFreesTheSeatsForTheNextBuyer() {
        World w = new World();
        SeatMapCache feed = new SeatMapCache(w.holds, SEC, 100);
        Booking ana = buy(w, "ana", SEATS, 0);
        long version = w.holds.version(SHOW);
        List<String> revoked = w.bookings.cancel(ana.id(), 3 * SEC);
        assertEquals(List.of("bk-1-E7", "bk-1-E8"), revoked);
        assertEquals(BookingStatus.REFUNDED, ana.status());
        assertTrue(w.gateway.refunded(ana.id()));
        assertEquals(List.of(SeatStatus.FREE, SeatStatus.FREE),
                feed.deltasSince(SHOW, version).stream().map(SeatMapCache.Delta::status).toList());
        assertEquals(SeatStatus.FREE, seat(w, "E7", 3 * SEC));

        Booking ben = buy(w, "ben", SEATS, 4 * SEC);
        assertEquals(BookingStatus.CONFIRMED, ben.status(), String.valueOf(ben.reason()));
        assertEquals(revoked, w.bookings.cancel(ana.id(), 6 * SEC), "a repeat says the same");
        assertEquals(SeatStatus.SOLD, seat(w, "E7", 6 * SEC), "and does not touch Ben's seats");
        assertEquals(1L, w.gateway.counters().get("refunds"), "nor pays twice");

        long doors = w.catalog.show(SHOW).startsAtEpochS();
        GateVerifier g = gate(w, "g1");
        g.sync(w.bookings.revokedTickets(), List.of());
        assertEquals(Verdict.REVOKED, g.scan(ana.tickets().get(0).qr(), doors));
        assertEquals(Verdict.ADMIT, g.scan(ben.tickets().get(0).qr(), doors));
        assertEquals(0L, w.bookings.counters().get("ended_refunded"), "that one counts lost seats, an alert");
        assertEquals(1L, w.bookings.counters().get("cancelled"));
        assertEquals(2L, w.bookings.counters().get("seats_freed"));
        assertTrue(w.bookings.audit().ok());
        assertEquals(2, w.db.soldTotal());
    }

    @Test
    void theStepsRunInOneOrderAndNoneCanBeSkipped() {
        World w = new World();
        Booking ana = buy(w, "ana", SEATS, 0);
        assertEquals(Next.DONE, w.bookings.free(ana, 2 * SEC), "not being cancelled");
        assertEquals(Next.REVOKE, w.bookings.startCancel(ana.id(), 3 * SEC));
        assertEquals(Next.REVOKE, w.bookings.free(ana, 3 * SEC), "the tickets come first");
        assertEquals(Next.REVOKE, w.bookings.refund(ana, 3 * SEC));
        assertEquals(Outcome.TAKEN, w.holds.hold(SHOW, SEATS, "ben", 3 * SEC).outcome());
        assertTrue(w.gateway.charged(ana.id()));
        assertEquals(Next.REFUND, w.bookings.revoke(ana, 4 * SEC));
        assertEquals(Next.REFUND, w.bookings.free(ana, 4 * SEC), "then the money");
        assertEquals(Outcome.TAKEN, w.holds.hold(SHOW, SEATS, "ben", 4 * SEC).outcome());
        assertEquals(Next.FREE, w.bookings.refund(ana, 5 * SEC));
        assertEquals(Outcome.TAKEN, w.holds.hold(SHOW, SEATS, "ben", 5 * SEC).outcome());
        assertEquals(Next.DONE, w.bookings.free(ana, 6 * SEC));
        assertEquals(Outcome.HELD, w.holds.hold(SHOW, SEATS, "ben", 6 * SEC).outcome());
    }

    @Test
    void aCancelThatBreaksOffAfterAnyStepIsFinishedByTheBackgroundJob() {
        for (int steps = 0; steps <= 2; steps++) {
            World w = new World();
            Booking ana = buy(w, "ana", SEATS, 0);
            w.bookings.startCancel(ana.id(), 3 * SEC);
            if (steps > 0) {
                w.bookings.revoke(ana, 3 * SEC);
            }
            if (steps > 1) {
                w.bookings.refund(ana, 3 * SEC);
            }
            assertEquals(BookingStatus.CANCELLING, ana.status());
            assertEquals(0, w.bookings.recover(30 * SEC, () -> 4 * SEC), "too early: the request may only be slow");
            assertEquals(1, w.bookings.recover(30 * SEC, () -> 40 * SEC));
            assertEquals(BookingStatus.REFUNDED, ana.status());
            assertEquals(List.of("bk-1-E7", "bk-1-E8"), w.bookings.cancel(ana.id(), 41 * SEC), "the same answer");
            assertEquals(1L, w.gateway.counters().get("refunds"));
            assertEquals(BookingStatus.CONFIRMED, buy(w, "ben", SEATS, 50 * SEC).status());
            assertTrue(w.bookings.audit().ok(), "after " + steps + " steps");
        }
    }

    @Test
    void aCancelWhoseChangeFeedFailsIsRepeatedUntilEverybodyKnows() {
        World w = new World();
        AtomicBoolean broken = new AtomicBoolean();
        w.holds.addListener((show, seat, status, version, now) -> {
            if (broken.get()) {
                throw new IllegalStateException("the feed does not answer");
            }
        });
        SeatMapCache feed = new SeatMapCache(w.holds, SEC, 100);
        Booking ana = buy(w, "ana", SEATS, 0);
        long version = w.holds.version(SHOW);
        broken.set(true);
        assertThrows(IllegalStateException.class, () -> w.bookings.cancel(ana.id(), 3 * SEC));
        assertEquals(BookingStatus.CANCELLING, ana.status(), "freed in the database, but nobody was told");
        broken.set(false);
        w.bookings.cancel(ana.id(), 4 * SEC);
        assertEquals(BookingStatus.REFUNDED, ana.status());
        assertEquals(List.of(SeatStatus.FREE, SeatStatus.FREE),
                feed.deltasSince(SHOW, version).stream().map(SeatMapCache.Delta::status).toList());
        assertEquals(2L, w.bookings.counters().get("seats_freed"), "counted once");
        assertEquals(BookingStatus.CONFIRMED, buy(w, "ben", SEATS, 5 * SEC).status());
    }

    @Test
    void aSaleThatBreaksOffBeforeTheHoldNodeKnowsIsMirroredByTheRetry() {
        World w = new World();
        AtomicBoolean broken = new AtomicBoolean();
        w.holds.addListener((show, seat, status, version, now) -> {
            if (broken.get()) {
                throw new IllegalStateException("the feed does not answer");
            }
        });
        // Ana pays so late that Cai's hold on E8, E9 has come and gone. Her sale is in the database
        // when clearing that old hold fails, because the feed cannot be told that E9 is free.
        String h = w.holds.hold(SHOW, SEATS, "ana", 0).token();
        Booking ana = w.bookings.start("ana", SHOW, h, "k", SEC).booking();
        assertEquals(Outcome.HELD, w.holds.hold(SHOW, List.of("E8", "E9"), "cai", 16 * MIN).outcome());
        long late = 27 * MIN;
        w.bookings.pay(ana, late);
        broken.set(true);
        assertThrows(IllegalStateException.class, () -> w.bookings.confirm(ana, late));
        assertEquals("bk-1", w.db.sale(SHOW, w.catalog.screenOf(SHOW).seat("E7").index()).bookingId());
        broken.set(false);
        w.bookings.runToEnd(ana, () -> late + SEC);
        assertEquals(BookingStatus.CONFIRMED, ana.status());
        assertEquals(SeatStatus.SOLD, seat(w, "E7", late + SEC));
        assertEquals(Outcome.TAKEN, w.holds.hold(SHOW, SEATS, "ben", late + SEC).outcome());
    }

    @Test
    void cancelledSeatsNoLongerCountAgainstThePersonalLimit() {
        for (boolean replicated : new boolean[] {false, true}) {
            HoldService.Config hc = new HoldService.Config();
            hc.maxSeatsPerUser = 4;
            hc.replicated = replicated;
            World w = new World(hc);
            Booking ana = buy(w, "ana", List.of("A1", "A2", "A3", "A4"), 0);
            assertEquals(Outcome.LIMIT, w.holds.hold(SHOW, SEATS, "ana", 2 * SEC).outcome());
            w.bookings.cancel(ana.id(), 3 * SEC);
            if (replicated) {
                w.holds.crash(w.router.nodeFor(SHOW), 4 * SEC); // the replica must know of the cancel, too
            }
            assertEquals(Outcome.HELD, w.holds.hold(SHOW, List.of("A1", "A2", "A3", "A4"), "ana", 5 * SEC).outcome());
            assertEquals(Outcome.LIMIT, w.holds.hold(SHOW, SEATS, "ana", 6 * SEC).outcome());
        }
    }

    @Test
    void aCancelWorksWhileTheHoldNodeIsDown() {
        World w = new World();
        SeatMapCache feed = new SeatMapCache(w.holds, SEC, 100);
        Booking ana = buy(w, "ana", SEATS, 0);
        String node = w.router.nodeFor(SHOW);
        w.holds.crash(node, 2 * SEC);
        long version = w.holds.version(SHOW);
        w.bookings.cancel(ana.id(), 3 * SEC);
        assertEquals(BookingStatus.REFUNDED, ana.status());
        assertEquals(2, feed.deltasSince(SHOW, version).size());
        assertEquals(SeatStatus.FREE, seat(w, "E7", 3 * SEC));
        w.holds.restart(node, 4 * SEC);
        assertEquals(BookingStatus.CONFIRMED, buy(w, "ben", SEATS, 5 * SEC).status());
    }

    @Test
    void theDatabaseFreesASeatOnlyForTheSaleThatIsBeingCancelled() {
        InventoryDb db = InventoryDb.sync();
        int[] seats = {1, 2};
        assertEquals(0, db.freeSold("s", seats, "b1", List.of(1L, 1L), 0), "nothing sold yet");
        db.markSold("s", 10, seats, "b1", "u1", 0);
        List<Long> v = db.versions("s", seats);
        assertEquals(0, db.freeSold("s", seats, "b2", v, 1), "another booking");
        assertEquals(0, db.freeSold("s", seats, "b1", List.of(0L, 0L), 1), "another version");
        assertEquals(2, db.freeSold("s", seats, "b1", v, 1));
        assertEquals(0, db.freeSold("s", seats, "b1", v, 2), "a repeat");
        db.markSold("s", 10, seats, "b2", "u2", 3);
        assertEquals(0, db.freeSold("s", seats, "b1", v, 4), "sold to somebody else since");
        assertEquals("b2", db.sale("s", 1).bookingId());
    }

    @Test
    void aSeatHasOneTicketThatIsNotRevoked() {
        InventoryDb db = InventoryDb.sync();
        InventoryDb.TicketRow old = new InventoryDb.TicketRow("t1", "b1", "s", 1);
        InventoryDb.TicketRow next = new InventoryDb.TicketRow("t2", "b2", "s", 1);
        assertTrue(db.insertTicket(old, 0));
        assertFalse(db.insertTicket(next, 1));
        db.revokeTickets(List.of("t1"), 2);
        long writes = db.writes();
        db.revokeTickets(List.of("t1"), 3);
        assertEquals(writes, db.writes(), "a repeat writes nothing");
        assertTrue(db.insertTicket(next, 4));
        assertFalse(db.insertTicket(old, 5), "a revoked ticket never comes back");
        assertFalse(db.insertTicket(new InventoryDb.TicketRow("t3", "b3", "s", 1), 6));
        assertEquals(List.of(), db.seatsWithTwoTickets());
        assertEquals(List.of(), db.tickets("b1"));
        db.failover(7);
        assertEquals(1, db.revokedTickets().size(), "the replica has the revocation");
        assertEquals("b1", db.ticket("t1").bookingId());
    }

    @Test
    void aBookingWhoseTicketsClashIsTakenBackWithItsSeats() {
        World w = new World();
        w.db.insertTicket(new InventoryDb.TicketRow("foreign", "bk-x", SHOW,
                w.catalog.screenOf(SHOW).seat("E8").index()), 0);
        Booking ana = buy(w, "ana", SEATS, 0);
        assertEquals(BookingStatus.REFUNDED, ana.status());
        assertTrue(w.gateway.refunded(ana.id()));
        assertEquals(List.of(), w.db.tickets(ana.id()), "the ticket for E7 is not left behind");
        assertEquals(SeatStatus.FREE, seat(w, "E7", 3 * SEC), "nor is the seat");
        assertEquals(1L, w.bookings.counters().get("ended_refunded"));
        assertThrows(IllegalStateException.class, () -> w.bookings.cancel(ana.id(), 4 * SEC), "never confirmed");
        assertTrue(w.bookings.audit().ok());
    }

    @Test
    void onlyAConfirmedAndUnusedBookingCanBeCancelled() {
        World w = new World();
        assertThrows(java.util.NoSuchElementException.class, () -> w.bookings.cancel("bk-9", 0));
        w.gateway.script("bk-1", Behavior.DECLINE);
        Booking declined = buy(w, "ana", SEATS, 0);
        assertThrows(IllegalStateException.class, () -> w.bookings.cancel(declined.id(), 3 * SEC));

        Booking used = buy(w, "ana", SEATS, 4 * SEC);
        w.bookings.recordAdmissions(List.of(used.tickets().get(0).ticketId(), "unknown"));
        assertThrows(IllegalStateException.class, () -> w.bookings.cancel(used.id(), 6 * SEC), "somebody went in");
        assertEquals(BookingStatus.CONFIRMED, used.status());
        assertTrue(w.gateway.charged(used.id()));
    }

    @Test
    void anOfflineGateAdmitsBothTicketsAndReportsTheOldOneWhenItSyncs() {
        World w = new World();
        Booking ana = buy(w, "ana", SEATS, 0);
        GateVerifier offline = gate(w, "g1");
        w.bookings.cancel(ana.id(), 3 * SEC);
        Booking ben = buy(w, "ben", SEATS, 4 * SEC);
        long doors = w.catalog.show(SHOW).startsAtEpochS();
        String old = ana.tickets().get(0).qr();
        assertEquals(Verdict.ADMIT, offline.scan(old, doors), "it cannot know");
        assertEquals(Verdict.ADMIT, offline.scan(ben.tickets().get(0).qr(), doors + 1), "Ben is let in all the same");
        assertEquals(List.of(), offline.admittedThenRevoked());
        offline.sync(w.bookings.revokedTickets(), List.of());
        assertEquals(List.of("bk-1-E7"), offline.admittedThenRevoked());
        assertEquals(Verdict.REVOKED, offline.scan(old, doors + 2));
        assertEquals(Verdict.REVOKED, offline.scan(ana.tickets().get(1).qr(), doors + 3));
    }

    @Test
    void aTicketUsedAtTheGateAndACancelAreSettledByWhoeverComesFirst() throws Exception {
        TicketPlatform p = new TicketPlatform(new TicketPlatform.Settings());
        try {
            GateVerifier g = p.gate(SHOW, "g1");
            long doors = p.catalog().show(SHOW).startsAtEpochS();
            for (String row : List.of("A", "B", "C", "D", "E", "F")) {
                for (int first = 5; first < 14; first += 2) {
                    String user = "u-" + row + first;
                    String h = p.holds().hold(SHOW, List.of(row + first, row + (first + 1)), user, p.nowMicros())
                            .token();
                    Booking b = p.bookings().runToEnd(p.bookings().start(user, SHOW, h, "k", p.nowMicros()).booking(),
                            p::nowMicros);
                    assertEquals(Verdict.ADMIT, g.scan(b.tickets().get(0).qr(), doors));
                    AtomicBoolean cancelled = new AtomicBoolean();
                    together(() -> p.syncGates(SHOW), () -> {
                        try {
                            p.bookings().cancel(b.id(), p.nowMicros());
                            cancelled.set(true);
                        } catch (IllegalStateException tooLate) {
                            cancelled.set(false);
                        }
                    });
                    p.syncGates(SHOW);
                    assertEquals(!cancelled.get(), p.gateway().charged(b.id()), "used and paid, or refunded");
                    assertEquals(cancelled.get(), g.admittedThenRevoked().contains(b.tickets().get(0).ticketId()),
                            "somebody inside without a seat is reported");
                }
            }
            assertTrue(p.bookings().audit().ok());
        } finally {
            p.stop();
        }
    }

    @Test
    void cancelsBuyersAndTheBackgroundJobRaceForOneSeatWithoutBreakingAnything() throws Exception {
        World w = new World();
        Booking owner = buy(w, "first", SEATS, 0);
        for (int round = 1; round <= 100; round++) {
            Booking old = owner;
            long at = round * 100 * SEC;
            ConcurrentLinkedQueue<Booking> winners = new ConcurrentLinkedQueue<>();
            AtomicInteger answers = new AtomicInteger();
            List<Runnable> all = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                all.add(() -> {
                    if (w.bookings.cancel(old.id(), at).size() == 2) {
                        answers.incrementAndGet();
                    }
                });
            }
            for (int i = 0; i < 3; i++) {
                String user = "u" + round + "-" + i;
                all.add(() -> {
                    HoldService.HoldResult h;
                    do {
                        h = w.holds.hold(SHOW, SEATS, user, at);
                    } while (h.outcome() != Outcome.HELD && winners.isEmpty());
                    if (h.outcome() == Outcome.HELD) {
                        winners.add(w.bookings.runToEnd(w.bookings.start(user, SHOW, h.token(), "k", at).booking(),
                                () -> at));
                    }
                });
            }
            all.add(() -> w.bookings.recover(0, () -> at));
            all.add(() -> w.holds.reapExpired(at));
            together(all.toArray(new Runnable[0]));
            assertEquals(2, answers.get(), "both cancels get the same answer");
            assertEquals(1, winners.size());
            owner = winners.peek();
            assertEquals(BookingStatus.CONFIRMED, owner.status(), String.valueOf(owner.reason()));
            assertEquals(2, w.db.soldTotal());
        }
        assertTrue(w.bookings.audit().ok(), w.bookings.audit().toString());
        assertEquals(100L, w.gateway.counters().get("refunds"));
        assertEquals(100L, w.bookings.counters().get("cancelled"));
        assertEquals(200L, w.bookings.counters().get("seats_freed"));
    }

    /** Runs all of them at the same moment and waits for the end; a failure in one fails the test. */
    private static void together(Runnable... parts) throws Exception {
        CyclicBarrier go = new CyclicBarrier(parts.length);
        ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        List<Thread> ts = new ArrayList<>();
        for (Runnable r : parts) {
            ts.add(Thread.ofPlatform().start(() -> {
                try {
                    go.await();
                    r.run();
                } catch (Throwable t) {
                    failures.add(t);
                }
            }));
        }
        for (Thread t : ts) {
            t.join();
        }
        assertEquals(List.of(), List.copyOf(failures));
    }
}
