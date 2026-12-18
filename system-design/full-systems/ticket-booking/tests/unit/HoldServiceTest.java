// Author: Animesh Kumar Dubey
package unit;

import static com.tutorials.tickets.examples.World.MIN;
import static com.tutorials.tickets.examples.World.SEC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.examples.World;
import com.tutorials.tickets.flash.SeatMapCache;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.HoldService.ConfirmOutcome;
import com.tutorials.tickets.inventory.HoldService.Outcome;
import com.tutorials.tickets.inventory.SeatStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The hold service: all-or-nothing holds, limits, expiry and the reaper, the token check at
 * confirm, crashes, replicas, rebalancing, and many threads racing for one pair of seats.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HoldServiceTest {

    private static final String SHOW = "shw-mum-1";

    private static int idx(World w, String seat) {
        return w.catalog.screenOf(SHOW).seat(seat).index();
    }

    @Test
    void aHoldTakesEverySeatOrNone() {
        World w = new World();
        assertEquals(Outcome.HELD, w.holds.hold(SHOW, List.of("E7", "E8"), "a", 0).outcome());
        HoldService.HoldResult r = w.holds.hold(SHOW, List.of("E8", "E9"), "b", 0);
        assertEquals(Outcome.TAKEN, r.outcome());
        assertEquals(List.of("E8"), r.conflicts());
        assertEquals(SeatStatus.FREE, w.holds.status(SHOW, idx(w, "E9"), 0), "E9 was not taken by the refusal");
    }

    @Test
    void invalidRequestsAreRefused() {
        World w = new World();
        assertEquals(Outcome.INVALID, w.holds.hold(SHOW, List.of("E7", "E7"), "a", 0).outcome());
        assertEquals(Outcome.INVALID, w.holds.hold(SHOW, List.of("Z99"), "a", 0).outcome());
        assertEquals(Outcome.INVALID, w.holds.hold("shw-none", List.of("A1"), "a", 0).outcome());
        assertEquals(Outcome.INVALID, w.holds.hold(SHOW, List.of(), "a", 0).outcome());
    }

    @Test
    void aPersonCannotHoldMoreThanTheCap() {
        HoldService.Config hc = new HoldService.Config();
        hc.maxSeatsPerUser = 5;
        World w = new World(hc);
        assertEquals(Outcome.HELD, w.holds.hold(SHOW, List.of("A1", "A2", "A3", "A4"), "a", 0).outcome());
        assertEquals(Outcome.LIMIT, w.holds.hold(SHOW, List.of("C7", "C8"), "a", 0).outcome());
        assertEquals(Outcome.HELD, w.holds.hold(SHOW, List.of("C7", "C8"), "b", 0).outcome());
    }

    @Test
    void anExpiredHoldReadsFreeAtOnceAndTheReaperPublishesIt() {
        HoldService.Config hc = new HoldService.Config();
        hc.ttlMicros = MIN;
        World w = new World(hc);
        SeatMapCache cache = new SeatMapCache(w.holds, SEC, 100);
        w.holds.hold(SHOW, List.of("E7", "E8"), "a", 0);
        assertEquals(SeatStatus.HELD, w.holds.status(SHOW, idx(w, "E7"), MIN - 1));
        assertEquals(SeatStatus.FREE, w.holds.status(SHOW, idx(w, "E7"), MIN));
        long v = w.holds.version(SHOW);
        assertEquals(1, w.holds.reapExpired(MIN + 1));
        assertEquals(2, cache.deltasSince(SHOW, v).size());
        assertEquals(0, w.holds.reapExpired(MIN + 2));
        assertEquals(0, w.holds.liveHolds(MIN + 2));
        assertEquals(Outcome.HELD, w.holds.hold(SHOW, List.of("E7"), "b", MIN + 3).outcome());
    }

    @Test
    void releaseAndExtendOnlyWorkOnALiveHold() {
        World w = new World();
        String t = w.holds.hold(SHOW, List.of("E7", "E8"), "a", 0).token();
        assertTrue(w.holds.extend(SHOW, t, 20 * MIN, SEC));
        assertEquals(SeatStatus.HELD, w.holds.status(SHOW, idx(w, "E7"), 15 * MIN));
        assertTrue(w.holds.release(SHOW, t, 16 * MIN));
        assertFalse(w.holds.release(SHOW, t, 16 * MIN));
        assertFalse(w.holds.extend(SHOW, "h-none", 30 * MIN, 16 * MIN));
        assertNull(w.holds.describeHold(SHOW, t, 16 * MIN));
    }

    @Test
    void confirmChecksTheTokenReacquiresFreeSeatsAndOtherwiseLoses() {
        HoldService.Config hc = new HoldService.Config();
        hc.ttlMicros = MIN;
        World w = new World(hc);
        String a = w.holds.hold(SHOW, List.of("E7", "E8"), "a", 0).token();
        assertEquals(ConfirmOutcome.CONFIRMED,
                w.holds.confirm(SHOW, List.of("E7", "E8"), a, "bk-a", "a", SEC).outcome());
        String b = w.holds.hold(SHOW, List.of("F7"), "b", 0).token();
        assertEquals(ConfirmOutcome.REACQUIRED,
                w.holds.confirm(SHOW, List.of("F7"), b, "bk-b", "b", 2 * MIN).outcome(), "lapsed but still free");
        String c = w.holds.hold(SHOW, List.of("G7"), "c", 0).token();
        w.holds.hold(SHOW, List.of("G7"), "d", 2 * MIN);
        HoldService.ConfirmResult lost = w.holds.confirm(SHOW, List.of("G7"), c, "bk-c", "c", 2 * MIN + 30 * SEC);
        assertEquals(ConfirmOutcome.LOST, lost.outcome());
        assertEquals(List.of("G7"), lost.conflicts());
        assertEquals("bk-a", w.db.sale(SHOW, idx(w, "E7")).bookingId());
        assertNull(w.db.sale(SHOW, idx(w, "G7")));
    }

    @Test
    void aCrashLosesHoldsAndRefusesUntilRestartButNeverLosesASale() {
        World w = new World();
        String node = w.router.nodeFor(SHOW);
        String t = w.holds.hold(SHOW, List.of("E7"), "a", 0).token();
        w.holds.confirm(SHOW, List.of("E7"), t, "bk-1", "a", SEC);
        w.holds.hold(SHOW, List.of("E12"), "b", 0);
        assertEquals(1, w.holds.crash(node, 2 * SEC));
        assertEquals(Outcome.NODE_DOWN, w.holds.hold(SHOW, List.of("A1"), "c", 3 * SEC).outcome());
        assertEquals(0, w.holds.nodesUp().get(node));
        w.holds.restart(node, 4 * SEC);
        assertEquals(SeatStatus.SOLD, w.holds.status(SHOW, idx(w, "E7"), 5 * SEC), "SOLD reloads from the database");
        assertEquals(SeatStatus.FREE, w.holds.status(SHOW, idx(w, "E12"), 5 * SEC), "the hold is gone");
    }

    @Test
    void aReplicatedNodeKeepsItsHoldsThroughACrash() {
        HoldService.Config hc = new HoldService.Config();
        hc.replicated = true;
        World w = new World(hc);
        String t = w.holds.hold(SHOW, List.of("E7", "E8"), "a", 0).token();
        assertEquals(0, w.holds.crash(w.router.nodeFor(SHOW), SEC));
        assertEquals(Outcome.TAKEN, w.holds.hold(SHOW, List.of("E8"), "b", 2 * SEC).outcome());
        assertEquals(ConfirmOutcome.CONFIRMED,
                w.holds.confirm(SHOW, List.of("E7", "E8"), t, "bk-1", "a", 3 * SEC).outcome());
    }

    @Test
    void rebalancingMovesUnitsWithTheirHolds() {
        World w = new World();
        int made = 0;
        for (var s : w.catalog.shows()) {
            if (!s.hot() && w.holds.hold(s.id(), List.of("A1"), "u", 0).outcome() == Outcome.HELD) {
                made++;
            }
        }
        w.router.addNode("hold-5");
        assertTrue(w.holds.rebalance() > 0);
        assertEquals(made, w.holds.liveHolds(SEC));
        assertTrue(w.holds.holdsPerNode().get("hold-5") > 0);
        for (var s : w.catalog.shows()) {
            if (!s.hot()) {
                assertEquals(Outcome.TAKEN, w.holds.hold(s.id(), List.of("A1"), "v", SEC).outcome(), s.id());
            }
        }
    }

    @Test
    void aSplitShowRefusesAHoldAcrossItsSlices() {
        World w = new World();
        w.router.pin("shw-concert", 4, List.of("hold-hot-1", "hold-hot-2", "hold-hot-3", "hold-hot-4"));
        w.holds.rebalance();
        assertEquals(Outcome.HELD, w.holds.hold("shw-concert", List.of("S001-R01-1", "S001-R01-2"), "a", 0).outcome());
        assertEquals(Outcome.CROSSES_SHARD,
                w.holds.hold("shw-concert", List.of("S025-R20-25", "S026-R01-1"), "a", 0).outcome());
    }

    @Test
    void manyThreadsRacingForTheSameSeatsGetExactlyOneHold() throws Exception {
        World w = new World();
        int threads = 16;
        CountDownLatch go = new CountDownLatch(1);
        ConcurrentLinkedQueue<Outcome> outcomes = new ConcurrentLinkedQueue<>();
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String user = "u" + i;
            ts.add(Thread.ofPlatform().start(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                outcomes.add(w.holds.hold(SHOW, List.of("E7", "E8"), user, 0).outcome());
            }));
        }
        go.countDown();
        for (Thread t : ts) {
            t.join();
        }
        assertEquals(1, outcomes.stream().filter(o -> o == Outcome.HELD).count());
        assertEquals(threads - 1, outcomes.stream().filter(o -> o == Outcome.TAKEN).count());
        assertNotNull(w.holds.counters());
    }
}
