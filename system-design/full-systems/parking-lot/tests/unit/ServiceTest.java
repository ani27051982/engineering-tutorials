package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.examples.Lab;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.model.VehicleType;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.Response;
import com.tutorials.parking.service.ServiceConfig;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The site service end to end, without HTTP: entries, exits, reservations, deferred payments.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ServiceTest {

    static SiteLayout site(int floors) {
        return SiteLayout.uniform("s1", "Test", new GeoPoint(52, 5), floors, SiteLayout.standardFloor());
    }

    private static Lab lab(ServiceConfig cfg) {
        return new Lab(cfg, Lab.at(9, 0), List.of(site(1)));
    }

    @Test
    void aResentEntryGetsTheSameTicketAndAnotherKeyForTheSamePlateIsRefused() {
        ParkingService s = lab(new ServiceConfig()).service;
        Response a = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1");
        Response b = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1");
        assertEquals(201, a.status());
        assertTrue(b.replayed());
        assertEquals(a.str("ticketId"), b.str("ticketId"));
        Response c = s.enter("s1", "E2", Vehicle.car("AB12"), null, "k2");
        assertEquals("DUPLICATE_PLATE", c.str("error"));
        assertEquals(a.str("ticketId"), c.str("ticketId"));
    }

    @Test
    void aVanIsTurnedAwayWhenTheLargeBaysAreFullEvenWithCompactBaysFree() {
        ParkingService s = lab(new ServiceConfig()).service;
        for (int i = 0; i < 10; i++) {
            assertEquals(201, s.enter("s1", "E1", new Vehicle("VAN" + i, VehicleType.VAN, false, false, false), null,
                    "v" + i).status());
        }
        Response r = s.enter("s1", "E1", new Vehicle("VAN10", VehicleType.VAN, false, false, false), null, "v10");
        assertEquals("FULL", r.str("error"));
        assertEquals(201, s.enter("s1", "E1", Vehicle.car("CAR1"), null, "c1").status());
    }

    @Test
    void anExitNeedsAKeyAndChargesOnce() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1").str("ticketId");
        lab.advanceMinutes(90);
        assertEquals(400, s.exit("s1", "X1", id, 0, null).status());
        Response r = s.exit("s1", "X1", id, 0, "x1");
        assertEquals(200, r.status());
        assertEquals(700, r.num("chargedMinor"));
        Response again = s.exit("s1", "X1", id, 0, "x1");
        assertTrue(again.replayed());
        assertEquals(1, lab.provider.charges());
        assertEquals(0, s.garage("s1").free(0, SpotType.COMPACT) - 60);
    }

    @Test
    void manyGatesExitingOneTicketAtOnceChargeOnceAndOpenOnce() throws Exception {
        for (int round = 0; round < 20; round++) {
            Lab lab = lab(new ServiceConfig());
            ParkingService s = lab.service;
            String id = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1").str("ticketId");
            lab.advanceMinutes(120);
            AtomicInteger opened = new AtomicInteger();
            ConcurrentHashMap<String, AtomicInteger> errors = new ConcurrentHashMap<>();
            CountDownLatch go = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
                for (int g = 0; g < 8; g++) {
                    String gate = "X" + g;
                    pool.submit(() -> {
                        go.await();
                        Response r = s.exit("s1", gate, id, 0, "key-" + gate);
                        if (r.status() == 200) {
                            opened.incrementAndGet();
                        } else {
                            errors.computeIfAbsent(r.str("error"), k -> new AtomicInteger()).incrementAndGet();
                        }
                        return null;
                    });
                }
                go.countDown();
            }
            assertEquals(1, opened.get());
            assertEquals(1, lab.provider.charges());
            assertEquals(1, s.exits(id));
            errors.keySet().forEach(e -> assertTrue(e.equals("PAYMENT_IN_PROGRESS") || e.equals("ALREADY_EXITED"), e));
        }
    }

    @Test
    void manyGatesEnteringAtOnceNeverShareABay() throws Exception {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(9, 0), List.of(site(2)));
        ParkingService s = lab.service;
        AtomicInteger ok = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(12)) {
            for (int g = 0; g < 12; g++) {
                int gate = g;
                pool.submit(() -> {
                    go.await();
                    for (int i = 0; i < 15; i++) {
                        if (s.enter("s1", "E" + gate, Vehicle.car("G" + gate + "C" + i), null, gate + "-" + i).ok()) {
                            ok.incrementAndGet();
                        }
                    }
                    return null;
                });
            }
            go.countDown();
        }
        assertEquals(140, ok.get());
        assertEquals(0L, s.audit().get("doubleAssignedSpots"));
        assertEquals(140, s.audit().get("occupiedSpots"));
    }

    @Test
    void reservationsHoldABayAtTheLeadTimeAndReleaseNoShows() {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(8, 0), List.of(site(1)));
        ParkingService s = lab.service;
        String r = s.reserve("s1", SpotType.EV, Lab.at(9, 0)).str("reservationId");
        assertEquals("BOOKED", s.reservation(r).str("state"));
        lab.advanceMinutes(45);
        assertEquals("HOLDING", s.reservation(r).str("state"));
        assertEquals(7, s.garage("s1").free(0, SpotType.EV));
        lab.advanceMinutes(31);
        assertEquals("NO_SHOW", s.reservation(r).str("state"));
        assertEquals(8, s.garage("s1").free(0, SpotType.EV));
        assertEquals(409, s.enter("s1", "E1", Vehicle.ev("LATE1"), r, "k").status());
    }

    @Test
    void reservationQuotaAndProtectedCapacity() {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(8, 0), List.of(site(1)));
        ParkingService s = lab.service;
        // 8 chargers, quota 30%: 2 bookings at once
        assertEquals(201, s.reserve("s1", SpotType.EV, Lab.at(8, 40)).status());
        String r2 = s.reserve("s1", SpotType.EV, Lab.at(8, 40)).str("reservationId");
        assertEquals("QUOTA", s.reserve("s1", SpotType.EV, Lab.at(8, 40)).str("error"));
        // walk-ins who want to charge take chargers until only the two booked ones are left
        for (int i = 0; i < 6; i++) {
            Response w = s.enter("s1", "E1", Vehicle.ev("W" + i), null, "w" + i);
            assertEquals("ev", w.str("spotType"));
        }
        Response seventh = s.enter("s1", "E1", Vehicle.ev("W6"), null, "w6");
        assertEquals("compact", seventh.str("spotType"), "the last two chargers are protected for the bookings");
        lab.advanceMinutes(25);
        assertEquals("HOLDING", s.reservation(r2).str("state"));
        assertEquals(0, lab.service.reservations().holdFailures());
    }

    @Test
    void deferredExitsAreCollectedOnceWhenTheProviderIsBack() {
        ServiceConfig cfg = new ServiceConfig();
        cfg.onPaymentFailure = ServiceConfig.OnPaymentFailure.DEFER;
        Lab lab = lab(cfg);
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1").str("ticketId");
        lab.advanceMinutes(120);
        lab.scripted.next("after", "before", "before");
        Response r = s.exit("s1", "X1", id, 0, "x1");
        assertEquals(200, r.status());
        assertEquals(700, r.num("deferredMinor"));
        assertEquals(700, s.deferredMinor());
        assertEquals(700, s.settleDeferred(), "the charge made before the timeout is found by its key");
        assertEquals(0, s.deferredMinor());
        assertEquals(1, lab.provider.charges());
        assertEquals(0, lab.provider.doubleCharges());
    }

    @Test
    void aBookingIsOnlyForAVehicleThatFitsItsBay() {
        ParkingService s = lab(new ServiceConfig()).service;
        String small = s.reserve("s1", SpotType.MOTORCYCLE, Lab.at(9, 0)).str("reservationId");
        Response van = s.enter("s1", "E1", new Vehicle("VAN1", VehicleType.VAN, false, false, false), small, "k1");
        assertEquals(409, van.status());
        assertEquals("WRONG_VEHICLE", van.str("error"));
        String charger = s.reserve("s1", SpotType.EV, Lab.at(9, 0)).str("reservationId");
        assertEquals("WRONG_VEHICLE", s.enter("s1", "E1", Vehicle.car("PETROL"), charger, "k2").str("error"));
        assertEquals("ev", s.enter("s1", "E1", Vehicle.ev("EV1"), charger, "k3").str("spotType"));
        assertEquals("ALREADY_USED", s.enter("s1", "E1", Vehicle.ev("EV2"), charger, "k4").str("error"));
        assertEquals("UNKNOWN_RESERVATION", s.enter("s1", "E1", Vehicle.ev("EV2"), "s1-R99999", "k5").str("error"));
    }

    @Test
    void aBookingForNowIsRefusedWhenNoBayIsFreeAndABookedDriverWithoutABayIsToldSo() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String later = s.reserve("s1", SpotType.EV, Lab.at(10, 0)).str("reservationId");
        for (int i = 0; i < 8; i++) { // more than 45 minutes before the start nothing is kept back
            assertEquals("ev", s.enter("s1", "E1", Vehicle.ev("W" + i), null, "w" + i).str("spotType"));
        }
        assertEquals("FULL", s.reserve("s1", SpotType.EV, Lab.at(9, 0)).str("error"));
        lab.advanceMinutes(60);
        assertEquals("NO_SPOT", s.enter("s1", "E1", Vehicle.ev("BOOKED"), later, "k").str("error"),
                "not EXPIRED: the driver is on time, the garage has no bay");
        lab.advanceMinutes(20);
        assertEquals("EXPIRED", s.enter("s1", "E1", Vehicle.ev("BOOKED"), later, "k").str("error"));
    }

    @Test
    void thePayStationNeverPromisesMoreTimeThanTheExitHonours() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1").str("ticketId");
        lab.advanceMinutes(9);
        Response free = s.pay(id, 0, "ps-0");
        assertEquals(0, free.num("chargedMinor"));
        assertEquals("2026-03-02T09:10:00Z", free.str("paidUntil"), "the end of the 10 free minutes");
        assertEquals(false, s.paidTokens().valid(id, free.str("paidToken"), Lab.at(9, 11)));
        lab.advanceMinutes(111);
        assertEquals("2026-03-02T11:15:00Z", s.pay(id, 0, "ps-1").str("paidUntil"));
        lab.advanceMinutes(14);
        Response again = s.pay(id, 0, "ps-2");
        assertEquals(0, again.num("chargedMinor"));
        assertEquals("2026-03-02T11:15:00Z", again.str("paidUntil"), "asking again does not buy more time");
        lab.advanceMinutes(14);
        assertEquals(300, s.exit("s1", "X1", id, 0, "x").num("chargedMinor"));
    }

    @Test
    void anOverstayIsChargedOnceAndIsWhatTheQuoteSaid() {
        for (int late = 16; late <= 240; late += 7) {
            Lab lab = lab(new ServiceConfig());
            ParkingService s = lab.service;
            String id = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1").str("ticketId");
            lab.advanceMinutes(20);
            s.pay(id, 0, "ps-1");
            lab.advanceMinutes(late);
            long due = s.quote(id, 0).num("dueMinor");
            if (late % 2 == 0) {
                assertEquals(due, s.exit("s1", "X1", id, 0, "x").num("chargedMinor"), late + " minutes later");
                continue;
            }
            Response again = s.pay(id, 0, "ps-2");
            assertEquals(due, again.num("chargedMinor"), "the pay station asks for the same, " + late + " minutes later");
            long left = java.time.Instant.parse(again.str("paidUntil")).toEpochMilli() - lab.clock.nowMillis();
            lab.clock.advanceMicros(left * 1_000);
            assertEquals(0, s.exit("s1", "X1", id, 0, "x").num("chargedMinor"), "its receipt is honoured");
        }
    }

    @Test
    void aTicketThatLeftOwesNothingAndSaysSo() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1").str("ticketId");
        lab.advanceMinutes(120);
        assertEquals(700, s.exit("s1", "X1", id, 0, "x").num("chargedMinor"));
        lab.advanceMinutes(240);
        Response q = s.quote(id, 0);
        assertEquals(409, q.status(), "the clock of a stay stops when the car leaves");
        assertEquals("ALREADY_EXITED", q.str("error"));
    }

    @Test
    void oldIdempotencyKeysAreDroppedAfterADay() {
        Lab lab = lab(new ServiceConfig());
        ParkingService s = lab.service;
        for (int i = 0; i < 50; i++) {
            String id = s.enter("s1", "E1", Vehicle.car("C" + i), null, "e" + i).str("ticketId");
            s.exit("s1", "X1", id, 0, "x" + i);
        }
        assertEquals(100, s.idempotency().size());
        lab.advanceMinutes(24 * 60);
        assertEquals(100, s.idempotency().size(), "a gate may still resend");
        lab.advanceMinutes(2);
        assertEquals(0, s.idempotency().size());
    }

    @Test
    void aDeferredExitOwesTheOpenChargeAndTheTimeAfterIt() {
        ServiceConfig cfg = new ServiceConfig();
        cfg.onPaymentFailure = ServiceConfig.OnPaymentFailure.DEFER;
        Lab lab = lab(cfg);
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("AB12"), null, "k1").str("ticketId");
        lab.advanceMinutes(60);
        lab.scripted.next("after", "before", "before");
        assertEquals(503, s.pay(id, 0, "ps").status());
        lab.advanceMinutes(360);
        lab.scripted.next("down", "down", "down");
        assertEquals(2000, s.exit("s1", "X1", id, 0, "x").num("deferredMinor"));
        assertEquals(2000, s.deferredMinor());
        assertEquals(2000, s.settleDeferred(), "the 400 taken at 10:00 is found, 1600 is charged");
        assertEquals(2000, lab.provider.chargedMinor());
        assertEquals(2000, s.ticket(id).paidMinor());
        assertEquals(0, s.deferredMinor());
    }
}
