// Author: Animesh Kumar Dubey
package unit;

import static com.tutorials.tickets.examples.World.MIN;
import static com.tutorials.tickets.examples.World.SEC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.booking.Booking;
import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.booking.BookingStatus;
import com.tutorials.tickets.booking.PaymentGateway;
import com.tutorials.tickets.booking.PaymentGateway.Behavior;
import com.tutorials.tickets.examples.World;
import com.tutorials.tickets.inventory.InventoryDb;
import com.tutorials.tickets.inventory.SeatStatus;
import com.tutorials.tickets.tickets.GateVerifier;
import com.tutorials.tickets.tickets.GateVerifier.Verdict;
import com.tutorials.tickets.tickets.TicketSigner;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The booking saga, the payment fake, the database's last lines of defence, and signed
 * tickets checked offline at the gate.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BookingAndTicketsTest {

    private static final String SHOW = "shw-mum-1";

    private static Booking book(World w, String user, List<String> seats, String key, long at) {
        String h = w.holds.hold(SHOW, seats, user, at).token();
        return w.bookings.start(user, SHOW, h, key, at + SEC).booking();
    }

    @Test
    void theHappyPathPaysConfirmsAndIssuesOneTicketPerSeat() {
        World w = new World();
        Booking b = book(w, "ana", List.of("E7", "E8"), "k1", 0);
        assertEquals(50_000, b.amountMinor());
        w.bookings.runToEnd(b, () -> 2 * SEC);
        assertEquals(BookingStatus.CONFIRMED, b.status());
        assertEquals(2, b.tickets().size());
        assertEquals(2, w.db.tickets(b.id()).size());
        assertEquals(SeatStatus.SOLD, w.holds.status(SHOW, w.catalog.screenOf(SHOW).seat("E8").index(), 3 * SEC));
        assertTrue(w.bookings.audit().ok());
        assertEquals(Map.of("bookings-west", 1), w.bookings.bookingsPerShard());
    }

    @Test
    void theSameIdempotencyKeyReturnsTheSameBooking() {
        World w = new World();
        Booking b = book(w, "ana", List.of("E7", "E8"), "k1", 0);
        BookingService.Started again = w.bookings.start("ana", SHOW, b.holdToken(), "k1", 5 * SEC);
        assertTrue(again.replay());
        assertSame(b, again.booking());
        assertEquals(1, w.bookings.all().size());
    }

    @Test
    void aKeyUsedAgainForAnotherHoldIsRefused() {
        World w = new World();
        Booking b = book(w, "ana", List.of("E7", "E8"), "k1", 0);
        String other = w.holds.hold(SHOW, List.of("F7", "F8"), "ana", SEC).token();
        BookingService.CheckoutException e = assertThrows(BookingService.CheckoutException.class,
                () -> w.bookings.start("ana", SHOW, other, "k1", 2 * SEC));
        assertEquals(422, e.httpStatus(), "the old booking would look like the new seats");
        e = assertThrows(BookingService.CheckoutException.class,
                () -> w.bookings.start("ana", "shw-mum-2", b.holdToken(), "k1", 2 * SEC));
        assertEquals(422, e.httpStatus());
        assertEquals(1, w.bookings.all().size());
    }

    @Test
    void simultaneousRequestsWithOneKeyAllGetTheBooking() throws Exception {
        World w = new World();
        String h = w.holds.hold(SHOW, List.of("E7", "E8"), "ana", 0).token();
        int keys = 50_000;
        AtomicInteger withoutBooking = new AtomicInteger();
        List<Thread> ts = new ArrayList<>();
        for (int k = 0; k < 4; k++) {
            ts.add(Thread.ofPlatform().start(() -> {
                for (int i = 0; i < keys; i++) { // the threads walk through the same keys side by side
                    if (w.bookings.start("ana", SHOW, h, "k" + i, SEC).booking() == null) {
                        withoutBooking.incrementAndGet();
                    }
                }
            }));
        }
        for (Thread t : ts) {
            t.join();
        }
        assertEquals(0, withoutBooking.get(), "a replay that found the key but not yet the booking");
        assertEquals(keys, w.bookings.all().size());
        assertEquals(3L * keys, w.bookings.counters().get("replays"));
    }

    @Test
    void aBookingWhoseTicketsCouldNotBeSignedIsFinishedLaterAndNotRefunded() {
        World w = new World();
        AtomicBoolean kmsUp = new AtomicBoolean();
        BookingService saga = new BookingService(w.catalog, w.holds, w.gateway, (t, show, seat, b, from, to) -> {
            if (!kmsUp.get()) {
                throw new IllegalStateException("the KMS does not answer");
            }
            return w.signer.sign(t, show, seat, b, from, to);
        }, new BookingService.Config());
        String h = w.holds.hold(SHOW, List.of("E7", "E8"), "ana", 0).token();
        Booking b = saga.start("ana", SHOW, h, "k1", SEC).booking();
        assertThrows(IllegalStateException.class, () -> saga.runToEnd(b, () -> 2 * SEC));
        assertEquals(BookingStatus.PAID, b.status(), "charged, the seats are sold, no ticket yet");
        assertEquals(0, saga.recover(30 * SEC, () -> 3 * SEC), "too early: the request may only be slow");
        assertEquals(0, saga.recover(30 * SEC, () -> 40 * SEC), "still down");
        kmsUp.set(true);
        assertEquals(1, saga.recover(30 * SEC, () -> 80 * SEC));
        assertEquals(BookingStatus.CONFIRMED, b.status(), String.valueOf(b.reason()));
        assertEquals(2, b.tickets().size());
        assertTrue(w.gateway.charged(b.id()));
        assertEquals(0, saga.recover(30 * SEC, () -> 200 * SEC), "nothing left to do");
        assertEquals(1, b.history().stream().filter(l -> l.contains(" sold to ")).count(), "sold once");
    }

    @Test
    void checkoutRefusesAnotherUsersHoldAndAnExpiredOne() {
        World w = new World();
        String h = w.holds.hold(SHOW, List.of("E7"), "ana", 0).token();
        BookingService.CheckoutException e = assertThrows(BookingService.CheckoutException.class,
                () -> w.bookings.start("ben", SHOW, h, "k", SEC));
        assertEquals(403, e.httpStatus());
        e = assertThrows(BookingService.CheckoutException.class,
                () -> w.bookings.start("ana", SHOW, h, "k", 11 * MIN));
        assertEquals(409, e.httpStatus());
        e = assertThrows(BookingService.CheckoutException.class,
                () -> w.bookings.start("ana", "shw-none", h, "k2", SEC));
        assertEquals(404, e.httpStatus());
    }

    @Test
    void aDeclinedCardReleasesTheSeats() {
        World w = new World();
        w.gateway.script("bk-1", Behavior.DECLINE);
        Booking b = book(w, "ana", List.of("E7", "E8"), "k1", 0);
        w.bookings.runToEnd(b, () -> 2 * SEC);
        assertEquals(BookingStatus.PAYMENT_DECLINED, b.status());
        assertEquals(SeatStatus.FREE, w.holds.status(SHOW, w.catalog.screenOf(SHOW).seat("E7").index(), 3 * SEC));
        assertFalse(w.gateway.charged(b.id()));
    }

    @Test
    void lostAnswersAreRetriedWithTheSameKeyAndChargeOnce() {
        World w = new World();
        w.gateway.script("bk-1", Behavior.TIMEOUT_BEFORE_CHARGE, Behavior.TIMEOUT_AFTER_CHARGE);
        Booking b = book(w, "ana", List.of("E7", "E8"), "k1", 0);
        w.bookings.runToEnd(b, () -> 2 * SEC);
        assertEquals(BookingStatus.CONFIRMED, b.status());
        assertEquals(3, b.paymentAttempts());
        assertEquals(List.of(), w.gateway.chargedTwice());
    }

    @Test
    void aProviderThatNeverAnswersFailsTheBookingWithoutACharge() {
        World w = new World();
        w.gateway.script("bk-1", Behavior.TIMEOUT_BEFORE_CHARGE, Behavior.TIMEOUT_BEFORE_CHARGE,
                Behavior.TIMEOUT_BEFORE_CHARGE);
        Booking b = book(w, "ana", List.of("E7", "E8"), "k1", 0);
        w.bookings.runToEnd(b, () -> 2 * SEC);
        assertEquals(BookingStatus.PAYMENT_FAILED, b.status());
        assertFalse(w.gateway.charged(b.id()));
        assertTrue(w.bookings.audit().ok());
    }

    @Test
    void theGatewayRatesAreDeterministicPerKey() {
        PaymentGateway g1 = new PaymentGateway(7);
        PaymentGateway g2 = new PaymentGateway(7);
        g1.declineRate = 0.5;
        g2.declineRate = 0.5;
        for (int i = 0; i < 50; i++) {
            assertEquals(g1.charge("k" + i, 100).status(), g2.charge("k" + i, 100).status());
        }
    }

    @Test
    void theDatabaseRefusesASecondSaleAndASecondTicketForASeat() {
        InventoryDb db = InventoryDb.sync();
        assertEquals(-1, db.markSold("s", 10, new int[] {1, 2}, "b1", "u1", 0));
        assertEquals(2, db.markSold("s", 10, new int[] {2, 3}, "b2", "u2", 1));
        assertEquals(-1, db.markSold("s", 10, new int[] {1, 2}, "b1", "u1", 2), "the same booking again is fine");
        assertTrue(db.insertTicket(new InventoryDb.TicketRow("t1", "b1", "s", 1), 3));
        assertTrue(db.insertTicket(new InventoryDb.TicketRow("t1", "b1", "s", 1), 4), "idempotent");
        assertFalse(db.insertTicket(new InventoryDb.TicketRow("t9", "b9", "s", 1), 5));
        assertEquals(List.of(), db.seatsWithTwoTickets());
    }

    @Test
    void anAsyncReplicaLosesTheLastLagWindowOnFailover() {
        InventoryDb db = new InventoryDb(InventoryDb.Replication.ASYNC, 100);
        db.markSold("s", 10, new int[] {1}, "b1", "u1", 0);
        db.markSold("s", 10, new int[] {2}, "b2", "u2", 150);
        assertEquals(1, db.failover(200), "the write at 150 had not reached the replica");
        assertEquals("b1", db.sale("s", 1).bookingId());
        assertEquals(null, db.sale("s", 2));
    }

    @Test
    void cancellingRefundsAndRevokesTheTickets() {
        World w = new World();
        Booking b = book(w, "ana", List.of("E7", "E8"), "k1", 0);
        w.bookings.runToEnd(b, () -> 2 * SEC);
        List<String> revoked = w.bookings.cancelAndRevoke(b.id(), 3 * SEC);
        assertEquals(List.of("bk-1-E7", "bk-1-E8"), revoked);
        assertTrue(w.gateway.refunded(b.id()));
        assertThrows(IllegalStateException.class, () -> w.bookings.cancelAndRevoke(b.id(), 4 * SEC));
        assertEquals(0L, w.bookings.counters().get("ended_refunded"), "that one counts lost seats, an alert");
        assertEquals(1L, w.bookings.counters().get("cancelled"));
    }

    @Test
    void theSameSeedSignsTheSameTicketAndOtherKeysDoNotVerify() {
        TicketSigner a = new TicketSigner("k1", 5);
        TicketSigner b = new TicketSigner("k1", 5);
        TicketSigner other = new TicketSigner("k1", 6);
        String qa = a.sign("t1", "s", "E7", "b1", 100, 200);
        assertEquals(qa, b.sign("t1", "s", "E7", "b1", 100, 200));
        GateVerifier gate = new GateVerifier("g", "s", Map.of("k1", a.publicKey()));
        assertEquals(Verdict.ADMIT, gate.scan(qa, 150));
        assertEquals(Verdict.BAD_SIGNATURE, gate.scan(other.sign("t2", "s", "E8", "b1", 100, 200), 150));
        assertEquals(Verdict.MALFORMED, gate.scan("not a ticket", 150));
        assertEquals("E7", TicketSigner.decode(qa).get("seatId"));
    }

    @Test
    void theGateChecksTheWindowAndRemembersScans() {
        TicketSigner s = new TicketSigner("k1", 5);
        GateVerifier g1 = new GateVerifier("g1", "s", Map.of("k1", s.publicKey()));
        GateVerifier g2 = new GateVerifier("g2", "s", Map.of("k1", s.publicKey()));
        String q = s.sign("t1", "s", "E7", "b1", 100, 200);
        assertEquals(Verdict.TOO_EARLY, g1.scan(q, 99));
        assertEquals(Verdict.TOO_LATE, g1.scan(q, 201));
        assertEquals(Verdict.ADMIT, g1.scan(q, 100));
        assertEquals(Verdict.ALREADY_SCANNED, g1.scan(q, 101));
        assertEquals(Verdict.ADMIT, g2.scan(q, 102), "offline, g2 cannot know");
        assertEquals(List.of("t1"), g2.sync(List.of(), g1.scanLog()));
        assertEquals(Verdict.ALREADY_SCANNED, g2.scan(q, 103));
        g1.sync(List.of("t2"), List.of());
        assertEquals(Verdict.REVOKED, g1.scan(s.sign("t2", "s", "E8", "b1", 100, 200), 150));
    }
}
