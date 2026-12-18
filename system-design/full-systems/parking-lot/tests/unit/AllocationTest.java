package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.alloc.AllocationStrategy;
import com.tutorials.parking.alloc.Allocator;
import com.tutorials.parking.alloc.CasAllocator;
import com.tutorials.parking.alloc.NaiveAllocator;
import com.tutorials.parking.alloc.NearestEntranceStrategy;
import com.tutorials.parking.core.FitRules;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotInfo;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.model.VehicleType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Fit rules, strategies and the three allocators, including real threads racing for spots.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AllocationTest {

    static Garage garage(int floors) {
        return new Garage(SiteLayout.uniform("s1", "Test", new GeoPoint(52, 5), floors, SiteLayout.standardFloor()),
                new VirtualClock(0), new EventBus());
    }

    @Test
    void fitRulesKeepVansOutOfCompactBaysAndChargersForElectricCars() {
        Vehicle van = new Vehicle("VAN1", VehicleType.VAN, false, false, false);
        Vehicle petrol = Vehicle.car("CAR1");
        Vehicle ev = Vehicle.ev("EV1");
        Vehicle moto = new Vehicle("M1", VehicleType.MOTORCYCLE, false, false, false);
        Vehicle permit = new Vehicle("P1", VehicleType.CAR, false, false, true);
        assertEquals(List.of(SpotType.LARGE), FitRules.preference(van));
        assertFalse(FitRules.fits(petrol, SpotType.EV));
        assertTrue(FitRules.fits(ev, SpotType.EV));
        assertFalse(FitRules.fits(petrol, SpotType.ACCESSIBLE));
        assertEquals(SpotType.ACCESSIBLE, FitRules.preference(permit).get(0));
        assertEquals(SpotType.MOTORCYCLE, FitRules.preference(moto).get(0));
        assertFalse(FitRules.fits(petrol, SpotType.MOTORCYCLE));
    }

    @Test
    void nearestPicksTheClosestFittingBayAcrossFloors() {
        Garage g = garage(2);
        for (int i : g.spotsOn(0, SpotType.COMPACT)) {
            g.compareAndSet(i, g.slot(i), SpotState.OCCUPIED, "x" + i);
        }
        Allocation a = new CasAllocator(new NearestEntranceStrategy()).allocate(g, Vehicle.car("A1"), "T1",
                SpotState.OCCUPIED);
        // floor 0 compact is full; the nearest car bay is floor 1's first compact, nearer than floor 0's large bays
        assertEquals("F1-C-01", g.info(a.spot()).id());
    }

    @Test
    void evFirstPutsADriverWhoWantsToChargeOnAChargerAndOthersNot() {
        Garage g = garage(1);
        Allocator a = new CasAllocator(AllocationStrategy.named("ev-first"));
        assertEquals(SpotType.EV, g.info(a.allocate(g, Vehicle.ev("E1"), "T1", SpotState.OCCUPIED).spot()).type());
        Vehicle noCharge = new Vehicle("E2", VehicleType.CAR, true, false, false);
        assertEquals(SpotType.COMPACT, g.info(a.allocate(g, noCharge, "T2", SpotState.OCCUPIED).spot()).type());
    }

    @Test
    void fillFloorFinishesTheCompactRowOnFloorZeroBeforeOpeningFloorOne() {
        Garage g = garage(2);
        Allocator a = new CasAllocator(AllocationStrategy.named("fill-floor"));
        for (int i = 0; i < 60; i++) {
            SpotInfo info = g.info(a.allocate(g, Vehicle.car("C" + i), "T" + i, SpotState.OCCUPIED).spot());
            assertEquals(0, info.floor());
            assertEquals(SpotType.COMPACT, info.type());
        }
        SpotInfo next = g.info(a.allocate(g, Vehicle.car("C60"), "T60", SpotState.OCCUPIED).spot());
        assertEquals(1, next.floor(), "a car prefers a compact bay on floor 1 to a large bay on floor 0");
        assertEquals(SpotType.COMPACT, next.type());
    }

    @Test
    void spreadSendsSimultaneousRequestsToDifferentFloors() {
        Garage g = garage(4);
        Allocator a = new CasAllocator(AllocationStrategy.named("spread"));
        Set<Integer> floors = new HashSet<>();
        for (int i = 0; i < 12; i++) {
            floors.add(g.info(a.allocate(g, Vehicle.car("C" + i), "T" + i, SpotState.OCCUPIED).spot()).floor());
        }
        assertEquals(4, floors.size());
    }

    @Test
    void naiveCheckThenSetGivesTwoGatesTheSameSpotWhenTheyInterleave() {
        Garage g = garage(1);
        AllocationStrategy s = new NearestEntranceStrategy();
        NaiveAllocator gateA = new NaiveAllocator(s,
                () -> new NaiveAllocator(s).allocate(g, Vehicle.car("B1"), "T-B", SpotState.OCCUPIED));
        Allocation a = gateA.allocate(g, Vehicle.car("A1"), "T-A", SpotState.OCCUPIED);
        assertEquals("F0-C-01", g.info(a.spot()).id());
        assertEquals(1, g.doubleAssignments());
        assertEquals(List.of("F0-C-01: T-B and T-A"), g.doubleAssignmentLog());
    }

    @Test
    void compareAndSetLosesTheRaceAndTakesTheNextCandidate() {
        Garage g = garage(1);
        CasAllocator cas = new CasAllocator(new NearestEntranceStrategy());
        var plan = cas.plan(g, Vehicle.car("A1"), CasAllocator.CANDIDATES, 1);
        Allocation b = cas.allocate(g, Vehicle.car("B1"), "T-B", SpotState.OCCUPIED);
        Allocation a = cas.commit(g, plan, "T-A", SpotState.OCCUPIED);
        assertEquals(1, a.conflicts());
        assertNotEquals(a.spot(), b.spot());
        assertEquals(0, g.doubleAssignments());
    }

    @Test
    void onlyTheHolderCanReleaseASpot() {
        Garage g = garage(1);
        Allocation a = new CasAllocator(new NearestEntranceStrategy()).allocate(g, Vehicle.car("A1"), "T-A",
                SpotState.OCCUPIED);
        assertFalse(g.release(a.spot(), "T-B"));
        assertEquals(SpotState.OCCUPIED, g.slot(a.spot()).state());
        assertTrue(g.release(a.spot(), "T-A"));
        assertEquals(SpotState.FREE, g.slot(a.spot()).state());
    }

    @Test
    void freeCountsAndEventSequenceFollowEveryChange() {
        Garage g = garage(1);
        long seq = g.seq();
        Allocation a = new CasAllocator(new NearestEntranceStrategy()).allocate(g, Vehicle.car("A1"), "T-A",
                SpotState.OCCUPIED);
        assertEquals(59, g.free(0, SpotType.COMPACT));
        assertEquals(seq + 1, g.seq());
        g.release(a.spot(), "T-A");
        assertEquals(60, g.free(0, SpotType.COMPACT));
        assertEquals(seq + 2, g.seq());
    }

    /** 16 real threads fill a floor through each safe allocator: every car gets its own bay. */
    @ParameterizedTest
    @ValueSource(strings = {"cas", "floor-lock"})
    void realThreadsNeverShareABay(String mode) throws Exception {
        for (String strategy : List.of("nearest", "spread")) {
            Garage g = garage(2);
            Allocator a = Allocator.named(mode, AllocationStrategy.named(strategy));
            Set<Integer> taken = ConcurrentHashMap.newKeySet();
            AtomicInteger ok = new AtomicInteger();
            AtomicInteger full = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
                for (int t = 0; t < 16; t++) {
                    int thread = t;
                    pool.submit(() -> {
                        start.await();
                        for (int i = 0; i < 12; i++) {
                            String id = "T" + thread + "-" + i;
                            Allocation x = a.allocate(g, Vehicle.car("C" + thread + "X" + i), id, SpotState.OCCUPIED);
                            if (x.ok()) {
                                assertTrue(taken.add(x.spot()), "bay given twice");
                                ok.incrementAndGet();
                            } else {
                                full.incrementAndGet();
                            }
                        }
                        return null;
                    });
                }
                start.countDown();
            }
            assertEquals(140, ok.get(), mode + "/" + strategy + ": 2 floors x 70 car bays");
            assertEquals(52, full.get());
            assertEquals(0, g.doubleAssignments());
        }
    }
}
