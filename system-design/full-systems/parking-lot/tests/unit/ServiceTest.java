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
}
