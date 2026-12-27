package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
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
import com.tutorials.parking.gate.Reconciler;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotSlot;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.model.VehicleType;
import com.tutorials.parking.sensor.SensorService;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.Response;
import com.tutorials.parking.service.ServiceConfig;
import com.tutorials.parking.ticket.Ticket;
import com.tutorials.parking.ticket.TicketState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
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
        assertEquals(1, active, "one car, one live ticket: the offline one was merged into it");
        assertEquals(0L, ((Number) s.audit().get("doubleAssignedSpots")).longValue());
        // The driver holds only the offline ticket. It was unknown after the merge: exit and pay
        // station answered 404, the car could not leave and its bay stayed taken.
        lab.advanceMinutes(60);
        Response left = s.exit("s1", "X1", offline.str("ticketId"), 0, "x1");
        assertEquals(200, left.status());
        assertEquals(400, left.num("chargedMinor"));
        assertEquals(0L, s.audit().get("activeTickets"));
        assertEquals(0, s.audit().get("occupiedSpots"));
    }

    @Test
    void bugABookingOfOneGarageWasCheckedInAtAnotherAndItsBayStayedTakenForEver() {
        SiteLayout other = SiteLayout.uniform("s2", "Riverside Mall", new GeoPoint(52.0, 5.0), 1, SiteLayout.standardFloor());
        Lab lab = new Lab(new ServiceConfig(), Lab.at(9, 0), List.of(site(), other));
        ParkingService s = lab.service;
        String booking = s.reserve("s1", SpotType.LARGE, Lab.at(9, 0)).str("reservationId");
        Response wrong = s.enter("s2", "E1", Vehicle.car("CROSS1"), booking, "e1");
        assertEquals(409, wrong.status(), "the bay number of the booking means another bay at s2");
        assertEquals("WRONG_SITE", wrong.str("error"));
        assertEquals("HOLDING", s.reservation(booking).str("state"), "the booking is still good at its own site");
        assertEquals(0, s.audit().get("occupiedSpots"));
        assertEquals(201, s.enter("s2", "E1", Vehicle.car("CROSS1"), null, "e2").status(), "the plate is free to enter");
        assertEquals(201, s.enter("s1", "E1", Vehicle.car("CROSS1"), booking, "e3").status());
    }

    @Test
    void bugAnOldTimedOutChargeWasTakenAsPaymentOfTheWholeLongerStay() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("LATE1"), null, "e").str("ticketId");
        lab.advanceMinutes(60);
        lab.scripted.next("after", "before", "before");
        assertEquals(503, s.pay(id, 0, "ps-1").status(), "400 was taken at 10:00, but the answer never came");
        lab.advanceMinutes(360);
        assertEquals(2000, s.quote(id, 0).num("dueMinor"));
        Response exit = s.exit("s1", "X1", id, 0, "x1");
        assertEquals(200, exit.status());
        assertEquals(2000, exit.num("chargedMinor"), "the 400 found under the old key and 1600 for the hours since");
        assertEquals("ch_1,ch_2", exit.str("chargeId"));
        assertEquals(2000, lab.provider.chargedMinor());
        assertEquals(2000, s.ticket(id).paidMinor());
        assertEquals(0, lab.provider.doubleCharges());
    }

    @Test
    void bugARetryAndATakeoverOfOnePaymentBothRecordedIt() throws Exception {
        // The retry of the request that gave up and another gate continue the same payment at the
        // same moment. The retry kept the old state object, so the other gate's compare-and-set
        // still found it and both believed that the payment was theirs.
        Ticket t = new Ticket("s1-T9", "s1", Vehicle.car("OWN1"), 0, Lab.at(9, 0), "E1", 1.0, null);
        t.apply(st -> st.startPayment("s1-T9:pay-1", "gate-1"));
        TicketState readByGate2 = t.state();
        t.apply(st -> ((TicketState.Paying) st).continuedBy("gate-1"));
        assertNotSame(readByGate2, t.state(), "gate 2 read the state before the retry, so its compare-and-set must fail");

        for (int round = 0; round < 200; round++) {
            Lab l = lab(new ServiceConfig());
            ParkingService s = l.service;
            String id = s.enter("s1", "E1", Vehicle.car("OWN" + round), null, "e").str("ticketId");
            l.advanceMinutes(120);
            l.scripted.next("after", "before", "before");
            assertEquals(503, s.exit("s1", "X1", id, 0, "k1").status());
            atOnce(2, g -> s.exit("s1", g == 0 ? "X1" : "X2", id, 0, g == 0 ? "k1" : "k2"));
            assertEquals(700, s.ticket(id).paidMinor(), "round " + round);
            assertEquals(1, s.exits(id));
        }
    }

    @Test
    void bugTheGateThatChargedWasRefusedBecauseAnotherGateLeftBetweenItsTwoSteps() throws Exception {
        for (int round = 0; round < 300; round++) {
            Lab lab = lab(new ServiceConfig());
            ParkingService s = lab.service;
            String id = s.enter("s1", "E1", Vehicle.car("STEP" + round), null, "e").str("ticketId");
            lab.advanceMinutes(120);
            Response[] answers = new Response[2];
            atOnce(2, g -> {
                for (int i = 0; answers[g] == null; i++) { // like a gate: ask again while the other one pays
                    Response r = s.exit("s1", "X" + (g + 1), id, 0, g + "-" + i);
                    answers[g] = "PAYMENT_IN_PROGRESS".equals(r.str("error")) ? null : r;
                }
            });
            long told = answers[0].num("chargedMinor") + answers[1].num("chargedMinor");
            assertEquals(700, told, "the gate that opened is the gate that charged, in round " + round);
        }
    }

    @Test
    void bugEnergyPaidAtThePayStationWasCountedAsMoneyForParking() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.ev("EV1"), null, "e").str("ticketId");
        lab.advanceMinutes(150);
        assertEquals(1630, s.pay(id, 18, "ps").num("chargedMinor"), "1000 for parking and 630 for energy");
        lab.advanceMinutes(120);
        assertEquals(500, s.quote(id, 0).num("dueMinor"), "two more hours, also when the exit gate leaves the kWh out");
        assertEquals(500, s.exit("s1", "X1", id, 0, "x").num("chargedMinor"));
    }

    @Test
    void bugAnOfflineExitForgotTheChargingEnergy() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.ev("EV2"), null, "e").str("ticketId");
        lab.advanceMinutes(180);
        GateController gate = new GateController(s, "s1", "X1", lab.clock, 0, s.paidTokens());
        gate.goOffline();
        assertEquals("OPEN_BILL_LATER", gate.exitOffline(id, null, 22));
        assertEquals("EXITED_CHARGED_LATER", gate.reconnect(0).get(0).get("resolution"));
        assertEquals(1770, lab.provider.chargedMinor(), "1000 for parking and 770 for 22 kWh");
    }

    @Test
    void bugAGateThatRestartedPrintedATicketNumberAgainAndReplacedAParkedCarsTicket() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String[] printed = new String[2];
        for (int start = 0; start < 2; start++) {
            GateController gate = new GateController(s, "s1", "E1", lab.clock, 1, s.paidTokens());
            gate.refreshLease();
            gate.goOffline();
            printed[start] = gate.enter(Vehicle.car("CAR" + start), "g-" + start).str("ticketId");
            gate.reconnect(0);
            lab.advanceMinutes(5);
        }
        assertNotEquals(printed[0], printed[1]);
        assertEquals("CAR0", s.ticket(printed[0]).vehicle().plate());
        assertEquals("CAR1", s.ticket(printed[1]).vehicle().plate());
        assertEquals(2L, s.audit().get("activeTickets"));
    }

    @Test
    void bugAJournalUploadedAgainBroughtBackACarThatHadLeft() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        GateController gate = new GateController(s, "s1", "E1", lab.clock, 1, s.paidTokens());
        gate.refreshLease();
        gate.goOffline();
        String id = gate.enter(Vehicle.car("BACK1"), "g-1").str("ticketId");
        List<GateController.OfflineEntry> journal = List.copyOf(gate.pendingEntries());
        gate.reconnect(0);
        lab.advanceMinutes(60);
        assertEquals(200, s.exit("s1", "X1", id, 0, "x").status());
        List<Map<String, Object>> again = new Reconciler(s).reconcile("s1", "E1", journal, List.of(), 0);
        assertEquals("DUPLICATE_ENTRY_IGNORED", again.get(0).get("resolution"));
        assertEquals("EXITED", s.ticket(id).state().name());
        assertEquals(0, s.audit().get("occupiedSpots"));
    }

    @Test
    void bugADebtWasRetriedForEverUnderTheKeyOfADeclinedCard() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("DEBT1"), null, "e").str("ticketId");
        lab.advanceMinutes(120);
        GateController gate = new GateController(s, "s1", "X1", lab.clock, 0, s.paidTokens());
        gate.goOffline();
        gate.exitOffline(id, null);
        lab.scripted.next("decline", "decline");
        assertEquals("DEBT_RECORDED", gate.reconnect(0).get(0).get("resolution"));
        assertEquals(0, s.settleDeferred(), "declined once more: that key is closed too");
        assertEquals(700, s.deferredMinor());
        assertEquals(700, s.settleDeferred(), "the card works now, and a new key reaches it");
        assertEquals(0, s.deferredMinor());
        assertEquals(700, s.ticket(id).paidMinor());
        assertEquals(1, lab.provider.charges());
    }

    @Test
    void bugTwoHoldsOfOneBookingClaimedTwoBaysAndOneWasNeverFreed() throws Exception {
        for (int round = 0; round < 300; round++) {
            Lab lab = lab(new ServiceConfig());
            ParkingService s = lab.service;
            s.reserve("s1", SpotType.EV, Lab.at(10, 0));
            lab.clock.advanceSeconds(46 * 60);
            atOnce(2, g -> s.tick()); // the background ticker and POST /admin/clock
            assertEquals(15, s.garage("s1").free(SpotType.EV), "one booking holds one bay, round " + round);
        }
    }

    @Test
    void bugBookingsAndWalkInsAtTheSameMomentCountedFirstAndActedLater() throws Exception {
        for (int round = 0; round < 300; round++) {
            Lab lab = lab(new ServiceConfig());
            ParkingService s = lab.service;
            AtomicInteger booked = new AtomicInteger();
            atOnce(6, g -> booked.addAndGet(s.reserve("s1", SpotType.EV, Lab.at(20, 0)).ok() ? 1 : 0));
            assertEquals(4, booked.get(), "30% of 16 chargers, round " + round);

            // two large bays are left and a booking that starts in 40 minutes needs one of them
            Garage g = s.garage("s1");
            s.reserve("s1", SpotType.LARGE, Lab.at(9, 40));
            for (int i = 0; g.free(SpotType.LARGE) > 2; i++) {
                if (g.info(i).type() == SpotType.LARGE) {
                    g.compareAndSet(i, g.slot(i), SpotState.OCCUPIED, "parked-" + i);
                }
            }
            atOnce(2, n -> s.enter("s1", "E" + (n + 1), new Vehicle("VAN" + n, VehicleType.VAN, false, false, false), null,
                    "v" + n));
            assertEquals(1, g.free(SpotType.LARGE), "one van gets in, the booking keeps its bay, round " + round);
        }
    }

    /** Runs a task on n threads that start together, and waits for all of them. */
    private static void atOnce(int n, IntConsumer task) throws Exception {
        CyclicBarrier go = new CyclicBarrier(n);
        List<Future<?>> all = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            for (int i = 0; i < n; i++) {
                int who = i;
                all.add(pool.submit(() -> {
                    go.await();
                    task.accept(who);
                    return null;
                }));
            }
        }
        for (Future<?> f : all) {
            f.get();
        }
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
