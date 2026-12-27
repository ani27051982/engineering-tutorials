// Author: Animesh Kumar Dubey
package regression;

import static com.tutorials.tickets.examples.World.MIN;
import static com.tutorials.tickets.examples.World.SEC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.booking.Booking;
import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.booking.BookingStatus;
import com.tutorials.tickets.booking.PaymentGateway;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.contention.ContentionBench;
import com.tutorials.tickets.contention.Strategy;
import com.tutorials.tickets.examples.World;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.InventoryDb;
import com.tutorials.tickets.inventory.OrphanRule;
import com.tutorials.tickets.inventory.SeatStatus;
import com.tutorials.tickets.tickets.GateVerifier;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions: each test switches one safeguard off, shows the bug it prevents, and
 * shows the safeguard on preventing it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static final String SHOW = "shw-mum-1";

    /** Ana's hold lapses while her bank is slow, Ben holds the seats, then both pay. */
    private static Booking[] race(boolean tokenCheck, boolean conditional, boolean unique, World[] out) {
        HoldService.Config hc = new HoldService.Config();
        hc.ttlMicros = 2 * MIN;
        hc.confirmChecksToken = tokenCheck;
        InventoryDb db = InventoryDb.sync();
        db.conditionalWrites = conditional;
        db.uniqueTickets = unique;
        BookingService.Config bc = new BookingService.Config();
        bc.paymentWindowMicros = 3 * MIN;
        World w = new World(hc, db, bc);
        out[0] = w;
        String ha = w.holds.hold(SHOW, List.of("E7", "E8"), "u-ana", 0).token();
        Booking a = w.bookings.start("u-ana", SHOW, ha, "k-ana", MIN).booking();
        HoldService.HoldResult hb = w.holds.hold(SHOW, List.of("E7", "E8"), "u-ben", 4 * MIN + 30 * SEC);
        assertEquals(HoldService.Outcome.HELD, hb.outcome());
        Booking b = w.bookings.start("u-ben", SHOW, hb.token(), "k-ben", 4 * MIN + 40 * SEC).booking();
        w.bookings.runToEnd(a, () -> 5 * MIN);
        w.bookings.runToEnd(b, () -> 5 * MIN + 20 * SEC);
        return new Booking[] {a, b};
    }

    @Test
    void bugConfirmWithoutTokenCheckSoldASeatTwice() {
        World[] w = new World[1];
        Booking[] bad = race(false, false, false, w);
        assertEquals(BookingStatus.CONFIRMED, bad[0].status());
        assertEquals(BookingStatus.CONFIRMED, bad[1].status());
        assertEquals(2, w[0].bookings.audit().seatsSoldTwice());

        Booking[] fixed = race(true, true, true, w);
        assertEquals(BookingStatus.REFUNDED, fixed[0].status(), "the late payment is refunded");
        assertEquals(BookingStatus.CONFIRMED, fixed[1].status(), "the live hold wins");
        assertTrue(w[0].gateway.refunded(fixed[0].id()));
        assertTrue(w[0].bookings.audit().ok());
    }

    @Test
    void bugConfirmWithoutTokenCheckTookSeatsFromALiveHold() {
        World[] w = new World[1];
        Booking[] stolen = race(false, true, true, w);
        assertEquals(BookingStatus.CONFIRMED, stolen[0].status(), "the lapsed hold's payment took the seats");
        assertEquals(BookingStatus.REFUNDED, stolen[1].status(), "the buyer holding them lost them after paying");
        assertEquals(0, w[0].bookings.audit().seatsSoldTwice(), "the conditional write still prevents a double sale");
    }

    @Test
    void bugPaymentRetryWithoutIdempotencyKeyChargedTwice() {
        for (boolean honour : new boolean[] {false, true}) {
            World w = new World();
            w.gateway.honourIdempotencyKeys = honour;
            String h = w.holds.hold(SHOW, List.of("J5", "J6"), "u-cai", 0).token();
            w.gateway.script("bk-1", PaymentGateway.Behavior.TIMEOUT_AFTER_CHARGE, PaymentGateway.Behavior.APPROVE);
            Booking b = w.bookings.start("u-cai", SHOW, h, "k", SEC).booking();
            w.bookings.runToEnd(b, () -> 2 * SEC);
            assertEquals(BookingStatus.CONFIRMED, b.status());
            assertEquals(honour ? List.of() : List.of("bk-1"), w.gateway.chargedTwice());
        }
    }

    @Test
    void bugAsyncFailoverLostASaleAndSoldTheSeatAgain() {
        for (InventoryDb.Replication mode : InventoryDb.Replication.values()) {
            InventoryDb db = new InventoryDb(mode, mode == InventoryDb.Replication.ASYNC ? 200_000 : 0);
            World w = new World(new HoldService.Config(), db, new BookingService.Config());
            String h = w.holds.hold(SHOW, List.of("H9", "H10"), "u-ana", 0).token();
            Booking a = w.bookings.start("u-ana", SHOW, h, "k-ana", 10_000).booking();
            w.bookings.runToEnd(a, () -> 50_000);
            int lost = db.failover(100_000);
            String node = w.router.nodeFor(SHOW);
            w.holds.crash(node, 100_000);
            w.holds.restart(node, 100_000);
            HoldService.HoldResult again = w.holds.hold(SHOW, List.of("H9", "H10"), "u-ben", SEC);
            if (mode == InventoryDb.Replication.ASYNC) {
                assertEquals(3, lost, "the sale and its two ticket rows");
                assertEquals(HoldService.Outcome.HELD, again.outcome(), "the lost sale makes the seats look free");
            } else {
                assertEquals(0, lost);
                assertEquals(HoldService.Outcome.TAKEN, again.outcome());
            }
        }
    }

    @Test
    void bugCancelledSeatsWereNeverSoldAgain() {
        World w = new World();
        String h = w.holds.hold(SHOW, List.of("E7", "E8"), "u-ana", 0).token();
        Booking a = w.bookings.start("u-ana", SHOW, h, "k-ana", SEC).booking();
        w.bookings.runToEnd(a, () -> 2 * SEC);
        w.bookings.cancel(a.id(), 3 * SEC);
        HoldService.HoldResult hb = w.holds.hold(SHOW, List.of("E7", "E8"), "u-ben", 4 * SEC);
        assertEquals(HoldService.Outcome.HELD, hb.outcome(), "the seats stayed SOLD to a refunded booking");
        Booking b = w.bookings.start("u-ben", SHOW, hb.token(), "k-ben", 5 * SEC).booking();
        w.bookings.runToEnd(b, () -> 6 * SEC);
        assertEquals(BookingStatus.CONFIRMED, b.status(), "a new ticket replaces the revoked one: " + b.reason());
        assertTrue(w.bookings.audit().ok());
    }

    @Test
    void bugClickOrderRowLocksDeadlocked() {
        ContentionBench.Workload w = ContentionBench.Workload.standard();
        w.durationMicros = 1_000_000;
        ContentionBench.Result click = ContentionBench.run(w, Strategy.PESSIMISTIC_CLICK_ORDER);
        ContentionBench.Result sorted = ContentionBench.run(w, Strategy.PESSIMISTIC_SORTED);
        assertTrue(click.deadlocks() > 10, "deadlocks " + click.deadlocks());
        assertEquals(0, sorted.deadlocks());
    }

    @Test
    void bugSingleSeatStrandedWithoutTheOrphanRule() {
        for (boolean rule : new boolean[] {false, true}) {
            HoldService.Config hc = new HoldService.Config();
            hc.orphanRule = rule;
            World w = new World(hc);
            w.holds.hold(SHOW, List.of("E5"), "u-a", 0);
            HoldService.HoldResult r = w.holds.hold(SHOW, List.of("E7", "E8"), "u-b", 0);
            Screen screen = w.catalog.screenOf(SHOW);
            SeatStatus[] snap = w.holds.snapshot(SHOW, 0);
            int stranded = OrphanRule.strandedSeats(screen, i -> snap[i] != SeatStatus.FREE);
            if (rule) {
                assertEquals(HoldService.Outcome.ORPHAN, r.outcome());
                assertEquals(List.of("E6"), r.conflicts());
                assertEquals(0, stranded);
            } else {
                assertEquals(HoldService.Outcome.HELD, r.outcome());
                assertEquals(1, stranded, "E6 is left alone between E5 and E7");
            }
        }
    }

    @Test
    void bugGateTrustedAnEditedTicketPayload() {
        World w = new World();
        String h = w.holds.hold(SHOW, List.of("E7", "E8"), "u-ana", 0).token();
        Booking b = w.bookings.start("u-ana", SHOW, h, "k", SEC).booking();
        w.bookings.runToEnd(b, () -> 2 * SEC);
        String qr = b.tickets().get(0).qr();
        int dot = qr.indexOf('.');
        String payload = new String(Base64.getUrlDecoder().decode(qr.substring(0, dot)), StandardCharsets.UTF_8);
        String edited = Base64.getUrlEncoder().withoutPadding().encodeToString(
                payload.replace("|E7|", "|K1|").getBytes(StandardCharsets.UTF_8)) + qr.substring(dot);
        GateVerifier gate = new GateVerifier("g1", SHOW, Map.of("k1", w.signer.publicKey()));
        long doors = w.catalog.show(SHOW).startsAtEpochS() - 1_800;
        assertEquals(GateVerifier.Verdict.BAD_SIGNATURE, gate.scan(edited, doors));
        assertEquals(GateVerifier.Verdict.ADMIT, gate.scan(qr, doors));
    }

    @Test
    void bugHoldNodeCrashLostHoldsUnlessReplicated() {
        for (boolean replicated : new boolean[] {false, true}) {
            HoldService.Config hc = new HoldService.Config();
            hc.replicated = replicated;
            World w = new World(hc);
            w.holds.hold(SHOW, List.of("C7", "C8"), "u-ana", 0);
            int lost = w.holds.crash(w.router.nodeFor(SHOW), SEC);
            assertEquals(replicated ? 0 : 1, lost);
        }
    }
}
