package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.location.CellPartitionMap;
import com.tutorials.ridesharing.location.LatestLocationStore;
import com.tutorials.ridesharing.location.LatestLocationStore.LocationRecord;
import com.tutorials.ridesharing.location.LocationIngestor;
import com.tutorials.ridesharing.location.LocationIngestor.PingResult;
import com.tutorials.ridesharing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The location path: cell-to-partition routing, hot-cell splits and rebalancing, the
 * latest-location store with its TTL, and the non-blocking, coalescing ingestor.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LocationPathTest {

    private static final Instant T0 = Instant.parse("2026-12-17T18:00:00Z");
    private static final GeoPoint ALEX = new GeoPoint(52.5219, 13.4132);      // Alexanderplatz
    private static final GeoPoint ZOO = new GeoPoint(52.5065, 13.3326);       // Zoologischer Garten
    private static final GeoPoint TEGEL = new GeoPoint(52.5597, 13.2877);

    // ------------------------------------------------------------ partition map

    @Test
    void placementIsAStableHashOfTheRoutingCell() {
        CellPartitionMap a = new CellPartitionMap(5, 8);
        CellPartitionMap b = new CellPartitionMap(5, 8);
        String fine = Geohash.encode(ALEX, 6);
        assertEquals(fine.substring(0, 5), a.routingCell(fine));
        assertEquals(a.partitionOf(fine), b.partitionOf(fine), "every router computes the same owner");
        assertEquals(a.partitionOf(fine), a.partitionOf(Geohash.encode(ALEX, 9)), "precision does not matter");
        assertEquals(Math.floorMod(CellPartitionMap.fnv1a(fine.substring(0, 5)), 8), a.partitionOf(fine));
        assertThrows(IllegalArgumentException.class, () -> a.routingCell("u33db"), "needs a finer hash");
    }

    @Test
    void splittingAHotCellRoutesByItsChildrenWithoutMovingAnythingYet() {
        CellPartitionMap map = new CellPartitionMap(5, 8);
        String fine = Geohash.encode(ALEX, 6);
        String base = fine.substring(0, 5);
        int before = map.partitionOf(fine);
        List<String> children = map.split(base);
        assertEquals(32, children.size());
        assertEquals(fine, map.routingCell(Geohash.encode(ALEX, 8)), "routing cell is now one character longer");
        for (String child : children) {
            assertEquals(before, map.partitionOf(child + "0"), "children start on the parent's partition");
        }
        assertEquals(List.of(base), map.splitCells());
    }

    @Test
    void splitHotAndRebalanceSpreadAHotCellOverPartitions() {
        CellPartitionMap map = new CellPartitionMap(5, 4);
        Map<String, Long> load = new TreeMap<>();
        String hot = Geohash.encode(ALEX, 5);
        // 32 busy children in one base cell (a stadium) plus three quiet cells elsewhere.
        for (char c : Geohash.BASE32.toCharArray()) {
            load.put(hot + c, 100L);
        }
        load.put(Geohash.encode(ZOO, 6), 200L);
        load.put(Geohash.encode(TEGEL, 6), 200L);
        load.put(Geohash.encode(new GeoPoint(52.45, 13.55), 6), 200L);
        assertEquals(List.of(hot), map.splitHot(load, 0.5));
        CellPartitionMap.Rebalance r = map.rebalance(load, 0.10);
        assertTrue(r.busiestShareBefore() > 0.8, "the hot cell's partition took most pings: " + r.busiestShareBefore());
        assertTrue(r.busiestShareAfter() < 0.4, "after the rebalance: " + r.busiestShareAfter());
        assertFalse(r.moved().isEmpty());
        long[] perPartition = map.loadByPartition(load);
        long total = 0;
        for (long n : perPartition) {
            total += n;
        }
        assertEquals(3_200 + 600, total, "rebalancing moves load, never loses it");
    }

    // ------------------------------------------------------------ latest location store

    @Test
    void storeKeepsTheNewestSequenceAndHidesExpiredRecords() {
        LatestLocationStore store = new LatestLocationStore(Duration.ofSeconds(15));
        assertEquals(LatestLocationStore.PutResult.STORED, store.put(new LocationRecord("d1", ALEX, 5, T0)));
        assertEquals(LatestLocationStore.PutResult.STALE, store.put(new LocationRecord("d1", ZOO, 4, T0)),
                "an older ping that arrives late does not move the driver back");
        assertEquals(LatestLocationStore.PutResult.STALE, store.put(new LocationRecord("d1", ZOO, 5, T0)),
                "a duplicate is dropped");
        assertEquals(ALEX, store.get("d1", T0.plusSeconds(14)).orElseThrow().point());
        assertTrue(store.get("d1", T0.plusSeconds(15)).isEmpty(), "15 s without a ping: gone from reads");
        assertEquals(List.of("d1"), store.expire(T0.plusSeconds(15)));
        assertEquals(0, store.size());
    }

    // ------------------------------------------------------------ ingestor

    private static LocationIngestor ingestor(ManualClock clock, int mailbox) {
        return new LocationIngestor(new CellPartitionMap(5, 4), new DriverIndex(6), Duration.ofSeconds(15),
                clock, mailbox);
    }

    @Test
    void pingsCoalesceInTheMailboxNewestWins() {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = ingestor(clock, 100);
        assertEquals(PingResult.QUEUED, in.ping("d1", ALEX, 1));
        assertEquals(PingResult.COALESCED, in.ping("d1", new GeoPoint(52.5220, 13.4140), 2));
        assertEquals(PingResult.STALE, in.ping("d1", new GeoPoint(52.5219, 13.4133), 1),
                "older than what is waiting in the same mailbox");
        assertEquals(1, in.pending());
        assertEquals(1, in.drainAll());
        assertEquals(new GeoPoint(52.5220, 13.4140), in.index().location("d1").orElseThrow());
        assertEquals(3, in.received());
        assertEquals(1, in.coalesced());
        assertEquals(1, in.stale());
    }

    @Test
    void aFullMailboxShedsNewDriversButStillTakesUpdatesForQueuedOnes() {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = ingestor(clock, 2);
        // Same cell, so the same partition and the same mailbox.
        in.ping("d1", ALEX, 1);
        in.ping("d2", ALEX, 1);
        assertEquals(PingResult.SHED, in.ping("d3", ALEX, 1));
        assertEquals(PingResult.COALESCED, in.ping("d1", ALEX, 2), "a queued driver's update replaces in place");
        assertEquals(1, in.shed());
    }

    @Test
    void aLatePingFromThePartitionTheDriverLeftDoesNotMoveItBack() {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 64), new DriverIndex(6),
                Duration.ofSeconds(15), clock, 100);
        String alexCell = Geohash.encode(ALEX, 6);
        String zooCell = Geohash.encode(ZOO, 6);
        assertNotEquals(in.map().partitionOf(alexCell), in.map().partitionOf(zooCell), "test needs two partitions");
        in.ping("d1", ZOO, 7);   // newer ping, from the new cell
        in.ping("d1", ALEX, 6);  // older ping, from the old cell, still in the other mailbox
        in.drain(in.map().partitionOf(zooCell));
        in.drain(in.map().partitionOf(alexCell));
        assertEquals(ZOO, in.index().location("d1").orElseThrow());
        assertEquals(1, in.stale());
    }

    @Test
    void silentDriversExpireFromTheIndexAfterTheTtl() {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = ingestor(clock, 100);
        in.ping("d1", ALEX, 1);
        in.ping("d2", ZOO, 1);
        in.drainAll();
        clock.advance(Duration.ofSeconds(10));
        in.ping("d2", ZOO, 2); // d2 still pings, d1's phone died
        in.drainAll();
        clock.advance(Duration.ofSeconds(6));
        assertFalse(in.isFresh("d1"));
        assertTrue(in.isFresh("d2"));
        assertEquals(List.of("d1"), in.expire());
        assertTrue(in.index().location("d1").isEmpty(), "dispatch no longer sees it");
        assertEquals(PingResult.QUEUED, in.ping("d1", ALEX, 1), "a restarted app may count from 1 again");
        in.drainAll();
        assertTrue(in.isFresh("d1"));
    }

    @Test
    void aPingNeverWaitsForTheIndexLockThatDispatchHolds() throws Exception {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = ingestor(clock, 100);
        DriverIndex index = in.index();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            pool.submit(() -> {
                synchronized (index) { // a long nearest search holds the index
                    locked.countDown();
                    release.await();
                }
                return null;
            });
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            Future<PingResult> ping = pool.submit(() -> in.ping("d1", ALEX, 1));
            assertEquals(PingResult.QUEUED, ping.get(5, TimeUnit.SECONDS),
                    "the ping returned while the index was locked");
            assertEquals(1, in.pending());
        } finally {
            release.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(1, in.drainAll());
    }
}
