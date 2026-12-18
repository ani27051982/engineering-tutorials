package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.alloc.CasAllocator;
import com.tutorials.parking.alloc.NaiveAllocator;
import com.tutorials.parking.alloc.NearestEntranceStrategy;
import com.tutorials.parking.core.Clock;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.DisplayBoard;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.events.OccupancyEvent;
import com.tutorials.parking.examples.Lab;
import com.tutorials.parking.gate.GateController;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotSlot;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.sensor.SensorService;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.Response;
import com.tutorials.parking.service.ServiceConfig;
import com.tutorials.parking.ticket.Ticket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One test per bug this lesson shows, or that was found while building it. Each test
 * switches the bug on where the code keeps the buggy path for teaching, shows the damage,
 * and shows the fix holding.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static SiteLayout site() {
        return SiteLayout.uniform("s1", "Central Station", new GeoPoint(52.0, 5.0), 2, SiteLayout.standardFloor());
    }

    private static Lab lab(ServiceConfig cfg) {
        return new Lab(cfg, Lab.at(9, 0), List.of(site()));
    }

    private static Garage garage() {
        return new Garage(site(), new VirtualClock(Lab.at(8, 0)), new EventBus());
    }

    @Test
    void bugNaiveCheckThenSetGaveTwoGatesTheSameSpot() {
        Garage bug = garage();
        int[] other = new int[1];
        NaiveAllocator gateA = new NaiveAllocator(new NearestEntranceStrategy(), () -> other[0] =
                new NaiveAllocator(new NearestEntranceStrategy()).allocate(bug, Vehicle.car("B"), "T-B", SpotState.OCCUPIED)
                        .spot());
        Allocation a = gateA.allocate(bug, Vehicle.car("A"), "T-A", SpotState.OCCUPIED);
        assertEquals(a.spot(), other[0], "both gates read the same free bay and both wrote it");
        assertEquals(1, bug.doubleAssignments());

        Garage fixed = garage();
        CasAllocator cas = new CasAllocator(new NearestEntranceStrategy());
        var plan = cas.plan(fixed, Vehicle.car("A"), CasAllocator.CANDIDATES, 0);
        Allocation b = cas.allocate(fixed, Vehicle.car("B"), "T-B", SpotState.OCCUPIED);
        Allocation a2 = cas.commit(fixed, plan, "T-A", SpotState.OCCUPIED);
        assertNotEquals(b.spot(), a2.spot());
        assertEquals(1, a2.conflicts(), "gate A lost one compare-and-set and took the next candidate");
        assertEquals(0, fixed.doubleAssignments());
    }

    @Test
    void bugTwoGatesExitedTheSameTicketAndChargedTwice() {
        ServiceConfig buggy = new ServiceConfig();
        buggy.exitStateCas = false;
        Lab bug = lab(buggy);
        String id = bug.service.enter("s1", "E1", Vehicle.car("DUP1"), null, "e").str("ticketId");
        bug.advanceMinutes(120);
        boolean[] once = {true};
        bug.service.naiveExitHook(() -> {
            if (once[0]) {
                once[0] = false;
                bug.service.exit("s1", "X2", id, 0, "x2");
            }
        });
        assertEquals(200, bug.service.exit("s1", "X1", id, 0, "x1").status());
        assertEquals(2, bug.service.ticket(id).payments());
        assertEquals(2, bug.service.exits(id));

        Lab fixed = lab(new ServiceConfig());
        String id2 = fixed.service.enter("s1", "E1", Vehicle.car("DUP1"), null, "e").str("ticketId");
        fixed.advanceMinutes(120);
        Response[] during = new Response[1];
        fixed.scripted.hook(() -> during[0] = fixed.service.exit("s1", "X2", id2, 0, "x2"));
        assertEquals(200, fixed.service.exit("s1", "X1", id2, 0, "x1").status());
        assertEquals(409, during[0].status());
        assertEquals("PAYMENT_IN_PROGRESS", during[0].str("error"));
        assertEquals(1, fixed.service.ticket(id2).payments());
        assertEquals(1, fixed.service.exits(id2));
    }

    @Test
    void bugAQuoteReadBeforeAnotherGatePaidWasChargedAgainAfterIt() throws Exception {
        // Found while building the lesson: the exit priced the ticket, then took the payment
        // slot. If another gate paid in between, the old price was charged a second time.
        // The fix prices the ticket after taking the slot, from the state it was taken from.
        for (int round = 0; round < 30; round++) {
            Lab lab = lab(new ServiceConfig());
            ParkingService s = lab.service;
            String id = s.enter("s1", "E1", Vehicle.car("RACE" + round), null, "e").str("ticketId");
            lab.advanceMinutes(120);
            AtomicInteger opened = new AtomicInteger();
            CountDownLatch go = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
                for (int g = 0; g < 6; g++) {
                    String gate = "X" + g;
                    pool.submit(() -> {
                        go.await();
                        if (s.exit("s1", gate, id, 0, "k-" + gate).status() == 200) {
                            opened.incrementAndGet();
                        }
                        return null;
                    });
                }
                go.countDown();
            }
            assertEquals(1, opened.get());
            assertEquals(1, lab.provider.charges(), "round " + round);
            assertEquals(700, s.ticket(id).paidMinor());
        }
    }

    @Test
    void bugRetryWithAFreshIdempotencyKeyChargedTheDriverTwice() {
        ServiceConfig buggy = new ServiceConfig();
        buggy.freshKeyPerRetry = true;
        Lab bug = lab(buggy);
        String id = bug.service.enter("s1", "E1", Vehicle.car("K1"), null, "e").str("ticketId");
        bug.advanceMinutes(120);
        bug.scripted.next("after");
        assertEquals(200, bug.service.exit("s1", "X1", id, 0, "x1").status());
        assertEquals(1400, bug.provider.chargedMinor(), "the charge that timed out was made again under a new key");
        assertEquals(1, bug.provider.doubleCharges());

        Lab fixed = lab(new ServiceConfig());
        String id2 = fixed.service.enter("s1", "E1", Vehicle.car("K1"), null, "e").str("ticketId");
        fixed.advanceMinutes(120);
        fixed.scripted.next("after");
        Response r = fixed.service.exit("s1", "X1", id2, 0, "x1");
        assertEquals(700, r.num("chargedMinor"));
        assertEquals(700, fixed.provider.chargedMinor());
        assertEquals(0, fixed.provider.doubleCharges());
    }

    @Test
    void bugSurgeReadAtExitChargedADriverForTheRushThatCameAfterThem() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String early = s.enter("s1", "E1", Vehicle.car("EARLY"), null, "e1").str("ticketId");
        Garage g = s.garage("s1");
        for (int i = 0; i < g.size() && g.occupancy() < 0.96; i++) {
            SpotSlot slot = g.slot(i);
            if (slot.state() == SpotState.FREE) {
                g.compareAndSet(i, slot, SpotState.OUT_OF_SERVICE, "event-day-block");
            }
        }
        lab.advanceMinutes(120);
        Ticket t = s.ticket(early);
        assertEquals(1.0, t.surge(), "the multiplier is fixed when the car comes in, when the garage was empty");
        Response q = s.quote(early, 0);
        assertEquals(700, q.num("dueMinor"), "two hours at the normal price, although the garage is now 96% full");
        assertFalse(q.body().toString().contains("surge: x"), q.body().toString());
    }

    @Test
    void bugBoardAppliedReorderedDeltasAndShowedFreeSpotsThatWereTaken() {
        int[] cap = {0, 10, 0, 0, 0};
        DisplayBoard delta = new DisplayBoard("s1", 0, cap, true);
        DisplayBoard absolute = new DisplayBoard("s1", 0, cap, false);
        // two cars come in (10 -> 9 -> 8); the second event overtakes the first on the way
        List<OccupancyEvent> arrived = List.of(new OccupancyEvent("s1", 2, 0, SpotType.COMPACT, 8, 10, 2),
                new OccupancyEvent("s1", 1, 0, SpotType.COMPACT, 9, 10, 1));
        for (OccupancyEvent e : arrived) {
            delta.accept(e);
            absolute.accept(e);
        }
        assertEquals(9, delta.free(SpotType.COMPACT), "deltas from a reordered feed: the late event added one back");
        assertEquals(8, absolute.free(SpotType.COMPACT), "absolute counts with a sequence number ignore the late event");
    }

    @Test
    void bugSingleSensorGlitchFreedAnOccupiedSpotAndItWasAssignedTwice() {
        for (boolean trustRaw : new boolean[] {true, false}) {
            Lab lab = lab(new ServiceConfig());
            ParkingService s = lab.service;
            Garage g = s.garage("s1");
            SensorService sensor = new SensorService(g, trustRaw, trustRaw ? 1 : 3);
            int first = g.indexOf(s.enter("s1", "E1", Vehicle.car("PARKED"), null, "e1").str("spot"));
            String action = sensor.reading(first, false); // one bad reading: the car is still there
            int second = g.indexOf(s.enter("s1", "E1", Vehicle.car("NEXT"), null, "e2").str("spot"));
            if (trustRaw) {
                assertEquals("released", action);
                assertEquals(first, second, "the bay with a car in it was handed out again");
                assertEquals(1, g.doubleAssignments());
            } else {
                assertEquals("pending", action);
                assertNotEquals(first, second);
                assertEquals(0, g.doubleAssignments());
            }
        }
    }

    @Test
    void bugLostEntryAnswerMadeTheOfflineGateIssueASecondTicket() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        Clock gateClock = lab.clock::nowMillis;
        GateController gate = new GateController(s, "s1", "E1", gateClock, 2, s.paidTokens());
        gate.refreshLease();
        Response offline = gate.enterAckLost(Vehicle.car("LOST1"), "g-1");
        assertTrue(offline.body().get("ticketId").toString().contains("OFF"), offline.body().toString());
        List<Map<String, Object>> rec = gate.reconnect(0);
        assertEquals("DUPLICATE_ACK_LOST", rec.get(0).get("resolution"));
        long active = ((Number) s.audit().get("activeTickets")).longValue();
        assertEquals(1, active, "one car, one live ticket: the offline one was voided");
        assertEquals(0L, ((Number) s.audit().get("doubleAssignedSpots")).longValue());
    }

    @Test
    void bugDeclinedCardReusedTheDeclinedIntentKeyAndTheNewCardWasNeverCharged() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("CARD1"), null, "e").str("ticketId");
        lab.advanceMinutes(120);
        lab.scripted.next("decline");
        Response declined = s.exit("s1", "X1", id, 0, "x1");
        assertEquals(402, declined.status());
        Response second = s.exit("s1", "X1", id, 0, "x2");
        assertEquals(200, second.status());
        assertEquals(700, second.num("chargedMinor"), "the second card went to the provider under a new intent key");
        assertEquals(1, lab.provider.charges());
        assertEquals(700, lab.provider.chargedMinor());
    }

    @Test
    void bugAbandonedPaymentLeftTheTicketStuckInPaying() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("STUCK1"), null, "e").str("ticketId");
        lab.advanceMinutes(120);
        lab.scripted.next("after", "before", "before");
        Response gaveUp = s.exit("s1", "X1", id, 0, "x1");
        assertEquals(503, gaveUp.status(), "outcome unknown after three timeouts; the gate gives up on this key");
        assertEquals("PAYING", s.ticket(id).state().name());
        Response other = s.exit("s1", "X2", id, 0, "x2-new");
        assertEquals(200, other.status(), "another gate takes the payment over instead of seeing 409 forever");
        assertEquals(700, other.num("chargedMinor"), "with the same intent key, so the earlier charge is found");
        assertEquals(1, lab.provider.charges());
        assertEquals(0, lab.provider.doubleCharges());
    }
}
