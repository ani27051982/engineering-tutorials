package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.alloc.CasAllocator;
import com.tutorials.parking.alloc.NearestEntranceStrategy;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.DisplayBoard;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.events.OccupancyEvent;
import com.tutorials.parking.examples.Lab;
import com.tutorials.parking.gate.GateController;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.partition.PartitionMap;
import com.tutorials.parking.search.SearchService;
import com.tutorials.parking.sensor.SensorService;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.ServiceConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Display boards, the search index, partitioning, sensors and offline gates.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SearchSensorGateTest {

    private static final GeoPoint CITY = new GeoPoint(52, 5);

    @Test
    void boardsFollowTheGarageThroughTheEventBus() {
        EventBus bus = new EventBus();
        SiteLayout l = SiteLayout.uniform("s1", "Test", CITY, 1, SiteLayout.standardFloor());
        DisplayBoard board = new DisplayBoard("s1", 0, l.counts()[0], false);
        bus.subscribe(board);
        Garage g = new Garage(l, new VirtualClock(0), bus);
        CasAllocator a = new CasAllocator(new NearestEntranceStrategy());
        for (int i = 0; i < 8; i++) {
            a.allocate(g, Vehicle.ev("E" + i), "T" + i, SpotState.OCCUPIED);
        }
        assertEquals(52, board.free(SpotType.COMPACT));
        assertEquals("FULL", new DisplayBoard("s1", 0, new int[5], false).view().get("ev"));
    }

    @Test
    void searchIgnoresLateEventsAndAddsAMarginForFillingGarages() {
        SearchService s = new SearchService(600_000);
        SiteLayout near = SiteLayout.uniform("near", "Near", CITY.offsetKm(1, 0), 1, SiteLayout.standardFloor());
        SiteLayout far = SiteLayout.uniform("far", "Far", CITY.offsetKm(5, 0), 1, SiteLayout.standardFloor());
        s.register(near);
        s.register(far);
        // the near garage lost 6 chargers in 6 minutes: 2 left
        for (int i = 1; i <= 6; i++) {
            s.ingest(new OccupancyEvent("near", i, 0, SpotType.EV, 8 - i, 8, i * 60_000L));
        }
        s.ingest(new OccupancyEvent("near", 3, 0, SpotType.EV, 5, 8, 7 * 60_000L)); // late and old: ignored
        List<SearchService.Hit> plain = s.nearest(CITY, SpotType.EV, 5, 6 * 60_000L, 60_000, 0.5, false);
        assertEquals("near", plain.get(0).siteId());
        assertEquals(2, plain.get(0).free());
        assertTrue(plain.get(0).recommended());
        List<SearchService.Hit> safe = s.nearest(CITY, SpotType.EV, 5, 6 * 60_000L, 60_000, 0.5, true);
        assertTrue(safe.get(0).margin() >= 2, "1 spot/min for 1 min of lag and 2 min of driving");
        assertFalse(safe.get(0).recommended());
        assertTrue(safe.get(1).recommended(), "the far garage is not filling");
    }

    @Test
    void consistentHashingMovesAboutOneNthOfSitesWhenAPartitionIsAdded() {
        PartitionMap m = new PartitionMap(8, 64);
        Map<String, Integer> before = new LinkedHashMap<>();
        for (int i = 0; i < 2_000; i++) {
            before.put("site-" + i, m.partitionOf("site-" + i));
        }
        int added = m.addPartition();
        int moved = 0;
        for (Map.Entry<String, Integer> e : before.entrySet()) {
            int now = m.partitionOf(e.getKey());
            if (now != e.getValue()) {
                moved++;
                assertEquals(added, now, "sites only move to the new partition");
            }
        }
        assertTrue(moved > 2_000 / 9 / 2 && moved < 2_000 / 9 * 2, "moved " + moved);
        m.pin("site-1", 3);
        assertEquals(3, m.partitionOf("site-1"));
    }

    @Test
    void weightedPlacementBalancesUnevenSites() {
        Map<String, Long> w = new LinkedHashMap<>();
        for (int i = 0; i < 100; i++) {
            w.put("s" + i, (long) (i % 10 == 0 ? 1_000 : 100));
        }
        long[] load = new long[4];
        PartitionMap.weighted(w, 4).forEach((k, p) -> load[p] += w.get(k));
        for (long l : load) {
            assertEquals(4_750, l, 100);
        }
    }

    @Test
    void debouncedSensorsBlockUnknownCarsButNeverFreeATicketedBay() {
        Garage g = new Garage(SiteLayout.uniform("s1", "Test", CITY, 1, SiteLayout.standardFloor()),
                new VirtualClock(0), new EventBus());
        SensorService s = new SensorService(g, false, 3);
        int free = g.spotsOn(0, SpotType.COMPACT)[0];
        assertEquals("pending", s.reading(free, true));
        assertEquals("pending", s.reading(free, true));
        assertEquals("blocked", s.reading(free, true));
        assertEquals(SpotState.OUT_OF_SERVICE, g.slot(free).state());
        for (int i = 0; i < 3; i++) {
            s.reading(free, false);
        }
        assertEquals(SpotState.FREE, g.slot(free).state());
        int taken = g.spotsOn(0, SpotType.COMPACT)[1];
        g.compareAndSet(taken, g.slot(taken), SpotState.OCCUPIED, "T1");
        s.reading(taken, false);
        s.reading(taken, false);
        assertEquals("mismatch-alert", s.reading(taken, false));
        assertEquals(SpotState.OCCUPIED, g.slot(taken).state(), "the ticket wins; an attendant checks");
        SensorService raw = new SensorService(g, true, 1);
        assertEquals("released", raw.reading(taken, false));
    }

    @Test
    void anOfflineGateHandsOutLeasedBaysAndTheJournalMergesWithoutDoubleCharges() {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(8, 0), List.of(
                SiteLayout.uniform("s1", "Test", CITY, 1, SiteLayout.standardFloor())));
        ParkingService s = lab.service;
        String early = s.enter("s1", "E2", Vehicle.car("EARLY"), null, "a").str("ticketId");
        lab.advanceMinutes(90);
        GateController gate = new GateController(s, "s1", "E1", lab.clock, 2, s.paidTokens());
        gate.refreshLease();
        assertEquals(2, gate.leaseLeft());
        gate.goOffline();
        assertEquals(201, gate.enter(Vehicle.car("OFF1"), "g1").status());
        assertEquals("OPEN_BILL_LATER", gate.exitOffline(early, null));
        List<GateController.OfflineEntry> journal = new ArrayList<>(gate.pendingEntries());
        List<Map<String, Object>> report = gate.reconnect(0);
        assertEquals("ACCEPTED", report.get(0).get("resolution"));
        assertEquals("EXITED_CHARGED_LATER", report.get(1).get("resolution"));
        assertEquals(700, s.ticket(early).paidMinor());
        // the same journal uploaded twice (the gate did not hear the first acknowledgement)
        List<GateController.OfflineExit> exits = List.of(new GateController.OfflineExit(early, lab.clock.nowMillis(),
                null));
        List<Map<String, Object>> again = new com.tutorials.parking.gate.Reconciler(s).reconcile("s1", "E1", journal,
                exits, 0);
        assertEquals("DUPLICATE_EXIT_IGNORED", again.get(again.size() - 1).get("resolution"));
        assertEquals(1, lab.provider.charges());
        assertEquals(0L, s.audit().get("doubleAssignedSpots"));
    }
}
