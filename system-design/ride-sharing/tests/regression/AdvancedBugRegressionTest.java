package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.dispatch.CityDispatcher;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Mode;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Offer;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Request;
import com.tutorials.ridesharing.dispatch.DriverLeases;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.location.CellPartitionMap;
import com.tutorials.ridesharing.location.LocationIngestor;
import com.tutorials.ridesharing.outbox.OutboxRelay;
import com.tutorials.ridesharing.outbox.PaymentGateway;
import com.tutorials.ridesharing.outbox.SimulatedCrash;
import com.tutorials.ridesharing.outbox.TripDatabase;
import com.tutorials.ridesharing.outbox.TripEvent;
import com.tutorials.ridesharing.outbox.TripEventProcessor;
import com.tutorials.ridesharing.pricing.SurgeSmoother;
import com.tutorials.ridesharing.region.CityRegionMap;
import com.tutorials.ridesharing.region.ReplicatedTripStore;
import com.tutorials.ridesharing.support.ManualClock;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for bugs that the scaled-out design invites. Each test is named after
 * the bug it prevents.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class AdvancedBugRegressionTest {

    private static final Instant T0 = Instant.parse("2026-12-17T18:00:00Z");
    private static final GeoPoint ALEX = new GeoPoint(52.5219, 13.4132);
    private static final GeoPoint ZOO = new GeoPoint(52.5065, 13.3326);

    /**
     * Bug: pings were ordered per partition only, so when a driver crossed into a cell
     * owned by another partition, a late ping still queued in the old partition moved the
     * driver back on the map.
     */
    @Test
    void bugLatePingFromTheOldPartitionTeleportedTheDriverBack() {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 64), new DriverIndex(6),
                Duration.ofSeconds(15), clock, 100);
        in.ping("d1", ZOO, 9);
        in.ping("d1", ALEX, 8);
        in.drain(in.map().partitionOf(Geohash.encode(ZOO, 6)));
        in.drain(in.map().partitionOf(Geohash.encode(ALEX, 6)));
        assertEquals(ZOO, in.index().location("d1").orElseThrow());
    }

    /**
     * Bug: an expired driver kept its last sequence number, so when the app restarted and
     * counted from 1 again every ping was dropped as stale and the driver never came back.
     */
    @Test
    void bugRestartedDriverAppWasIgnoredForeverAfterItsTtlExpired() {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 8), new DriverIndex(6),
                Duration.ofSeconds(15), clock, 100);
        in.ping("d1", ALEX, 500);
        in.drainAll();
        clock.advance(Duration.ofSeconds(20));
        in.expire();
        in.ping("d1", ALEX, 1);
        in.drainAll();
        assertTrue(in.isFresh("d1"));
    }

    /**
     * Bug: the accept from the driver's phone confirmed by driver id only, so a late
     * accept of a lapsed offer assigned the driver to the old trip while the new trip
     * (offered after the lapse) believed it had the driver too.
     */
    @Test
    void bugLateAcceptOfALapsedOfferStoleTheDriverFromTheNextTrip() {
        DriverLeases leases = new DriverLeases();
        var old = leases.tryOffer("d1", "t1", T0, Duration.ofSeconds(10)).orElseThrow();
        var fresh = leases.tryOffer("d1", "t2", T0.plusSeconds(10), Duration.ofSeconds(10)).orElseThrow();
        assertTrue(leases.confirm("d1", "t1", old.token(), T0.plusSeconds(11)).isEmpty());
        assertTrue(leases.confirm("d1", "t2", fresh.token(), T0.plusSeconds(12)).isPresent());
        assertEquals("t2", leases.lease("d1").orElseThrow().tripId());
    }

    /**
     * Bug: a decline that arrived after the offer had already lapsed and been re-offered
     * released the driver of the new offer and re-queued the trip a second time.
     */
    @Test
    void bugDeclineAfterTheOfferLapsedFreedTheNextDriver() {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 4), new DriverIndex(6),
                Duration.ofSeconds(15), clock, 100);
        in.ping("dA", AdvancedGoldenScenarios.east(300), 1);
        in.ping("dB", AdvancedGoldenScenarios.east(900), 1);
        in.drainAll();
        DriverLeases leases = new DriverLeases();
        CityDispatcher d = new CityDispatcher(in, leases, AdvancedGoldenScenarios.etaService(clock), clock,
                CityDispatcher.Config.city(Mode.GREEDY));
        Offer first = d.submit(new Request("t1", AdvancedGoldenScenarios.east(0), T0)).get(0);
        clock.advance(Duration.ofSeconds(10));
        Offer second = d.tick().get(0);
        assertTrue(d.decline(first).isEmpty(), "the stale decline is ignored");
        assertFalse(leases.isFree(second.driverId(), clock.instant()), "the new offer still holds its driver");
        assertEquals(1, d.outstandingCount());
        assertEquals(0, d.waitingCount());
    }

    /**
     * Bug: the payment relay generated a fresh idempotency key per attempt, so a relay that
     * crashed after charging charged again on restart. The key is now stored in the outbox
     * row with the trip's state change.
     */
    @Test
    void bugRelayRestartChargedTheRiderTwice() {
        TripDatabase db = new TripDatabase();
        PaymentGateway pay = new PaymentGateway(true);
        TripEventProcessor p = new TripEventProcessor(db);
        for (TripStatus s : new TripStatus[] {TripStatus.REQUESTED, TripStatus.MATCHED, TripStatus.ARRIVED,
                TripStatus.IN_PROGRESS, TripStatus.COMPLETED}) {
            p.apply(new TripEvent("e-" + s, "t1", s, "d1", 990));
        }
        OutboxRelay relay = new OutboxRelay(db, pay);
        relay.crashAfterNextCharge();
        try {
            relay.relayOnce();
        } catch (SimulatedCrash expected) {
            // the process died here
        }
        relay.relayOnce();
        assertEquals(1, pay.chargesFor("t1"));
        assertEquals("charge-t1", db.outbox().get(0).idempotencyKey());
    }

    /**
     * Bug: after a failover the old home region came back, still believed it owned the
     * city, and accepted trip writes that the new home never saw (split brain).
     */
    @Test
    void bugOldRegionKeptAcceptingWritesAfterFailover() {
        CityRegionMap regions = new CityRegionMap();
        regions.place("berlin", "eu-central", "eu-west");
        ReplicatedTripStore store = new ReplicatedTripStore("berlin", regions);
        store.write("eu-central", 1, "t1", "REQUESTED");
        store.failover();
        boolean fenced;
        try {
            store.write("eu-central", 1, "t1", "MATCHED");
            fenced = false;
        } catch (ReplicatedTripStore.FencedException e) {
            fenced = true;
        }
        assertTrue(fenced);
        assertTrue(store.trips("eu-west").isEmpty(), "the unreplicated write is lost, not split");
    }

    /**
     * Bug: a client whose trip request timed out retried it and got a second trip with a
     * second driver reserved. Requests with an idempotency key now return the first trip.
     */
    @Test
    void bugRetriedTripRequestReservedASecondDriver() {
        RideService rides = new RideService(new ManualClock(T0));
        rides.updateLocation("d1", new GeoPoint(52.5160, 13.4060));
        rides.updateLocation("d2", new GeoPoint(52.5204, 13.4055));
        GeoPoint pickup = new GeoPoint(52.52, 13.405);
        GeoPoint dropoff = new GeoPoint(52.57, 13.405);
        RideService.Requested a = rides.requestRide("r1", pickup, dropoff, "key-1");
        RideService.Requested b = rides.requestRide("r1", pickup, dropoff, "key-1");
        assertTrue(a.created());
        assertFalse(b.created());
        assertEquals(a.trip().id(), b.trip().id());
        assertEquals(1, rides.trips().size());
        assertEquals(1, rides.drivers().values().stream().filter(s -> s.name().equals("AVAILABLE")).count());
    }

    /**
     * Bug: the dead band also applied on the way back to 1.0x. A published 1.1x or 1.2x is
     * closer to 1.0x than the band of 0.3x, so riders paid it for ever after the crowd had gone.
     */
    @Test
    void bugSurgeNeverCameBackToNormalAfterTheCrowdHadGone() {
        for (int spike = 1; spike <= 20; spike++) { // samples of 5 s at the cap; 3, 8 and 9 got stuck
            SurgeSmoother smooth = new SurgeSmoother(0.4, 30, Duration.ofSeconds(30), 300);
            int second = 0;
            for (int i = 0; i < spike; i++) {
                smooth.update("u336x", 300, T0.plusSeconds(second += 5));
            }
            assertTrue(smooth.published("u336x") > 100, "the spike raised the price");
            for (int i = 0; i < 24; i++) {
                smooth.update("u336x", 100, T0.plusSeconds(second += 5));
            }
            assertEquals(100, smooth.published("u336x"), "two quiet minutes after " + spike + " samples");
            int changes = smooth.changes("u336x");
            smooth.update("u336x", 100, T0.plusSeconds(second + 60));
            assertEquals(changes, smooth.changes("u336x"), "and it stays there");
        }
    }

    /**
     * Bug: dispatch took a second copy of a request (redelivered by the queue in front of it)
     * for a new one and gave the trip a second driver. The lease protects a driver from a
     * second trip, not a trip from a second driver.
     */
    @Test
    void bugRequestDeliveredTwiceGotTwoDrivers() {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 4), new DriverIndex(6),
                Duration.ofSeconds(15), clock, 100);
        in.ping("dA", AdvancedGoldenScenarios.east(300), 1);
        in.ping("dB", AdvancedGoldenScenarios.east(900), 1);
        in.drainAll();
        DriverLeases leases = new DriverLeases();
        CityDispatcher d = new CityDispatcher(in, leases, AdvancedGoldenScenarios.etaService(clock), clock,
                CityDispatcher.Config.city(Mode.GREEDY));
        Request request = new Request("t1", AdvancedGoldenScenarios.east(0), T0);
        Offer offer = d.submit(request).get(0);
        assertTrue(d.submit(request).isEmpty(), "offered already");
        assertTrue(d.accept(offer).isPresent());
        assertTrue(d.submit(request).isEmpty(), "assigned already");
        assertEquals(1, leases.snapshot().size(), "one driver for one trip");
        assertTrue(d.tripEnded(offer.driverId(), offer.token()));
        assertEquals(0, d.waitingCount() + d.outstandingCount());
    }

    /** Starts a thread and returns once it waits for a lock. */
    private static Thread blocked(Runnable work) {
        Thread t = new Thread(work);
        t.start();
        while (t.getState() != Thread.State.BLOCKED && t.getState() != Thread.State.TERMINATED) {
            Thread.onSpinWait();
        }
        return t;
    }

    /**
     * Bug: the sequence check and the writes after it were separate steps. The workers of two
     * partitions, each with one ping of the same driver, both passed the check, and the older
     * position could be written last. The held index lock keeps both workers at the write.
     */
    @Test
    void bugTwoPartitionWorkersCouldWriteTheOlderPositionLast() throws Exception {
        for (int round = 0; round < 20; round++) {
            LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 64), new DriverIndex(6),
                    Duration.ofSeconds(15), new ManualClock(T0), 100);
            int oldPartition = in.map().partitionOf(Geohash.encode(ALEX, 6));
            int newPartition = in.map().partitionOf(Geohash.encode(ZOO, 6));
            in.ping("d1", ALEX, 8);
            in.ping("d1", ZOO, 9);
            Thread first;
            Thread second;
            synchronized (in.index()) {
                first = blocked(() -> in.drain(oldPartition));
                second = blocked(() -> in.drain(newPartition));
            }
            first.join();
            second.join();
            assertEquals(ZOO, in.index().location("d1").orElseThrow(), "the newest ping wins");
        }
    }

    /**
     * Bug: the expiry sweep removed a driver from the index after a new ping had just been
     * applied: the driver was online and pinging, but no search found it until its next ping.
     * In every second round the sweep is held at a silent driver "d0", after it took both
     * records out of the store and before it looks at d1.
     */
    @Test
    void bugSweepRemovedADriverWhoHadJustPingedAgain() throws Exception {
        for (int round = 0; round < 20; round++) {
            ManualClock clock = new ManualClock(T0);
            LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 4), new DriverIndex(6),
                    Duration.ofSeconds(15), clock, 100);
            in.ping("d1", ALEX, 1);
            if (round % 2 == 1) {
                in.ping("d0", ALEX, 1);
            }
            in.drainAll();
            clock.advance(Duration.ofSeconds(15));
            in.ping("d1", ALEX, 2);
            Thread sweep;
            Thread worker;
            synchronized (in.index()) {
                sweep = blocked(in::expire);
                worker = blocked(in::drainAll);
            }
            sweep.join();
            worker.join();
            assertTrue(in.isFresh("d1"));
            assertTrue(in.index().location("d1").isPresent(), "a driver with a fresh ping can be found");
            assertFalse(in.index().location("d0").isPresent(), "a silent one cannot");
        }
    }

    /**
     * Bug: the key alone decided what a retry is. A rider app that reused a key for another
     * route was told "ok" and given the trip of the old route.
     */
    @Test
    void bugReusedKeyForAnotherRouteGotTheOldTrip() {
        RideService rides = new RideService(new ManualClock(T0));
        rides.requestRide("r1", ALEX, ZOO, "key-1");
        assertThrows(RideService.KeyReusedException.class, () -> rides.requestRide("r1", ZOO, ALEX, "key-1"));
        assertThrows(RideService.KeyReusedException.class, () -> rides.requestRide("r1", ALEX, ALEX, "key-1"));
        assertTrue(rides.requestRide("r2", ZOO, ALEX, "key-1").created(), "another rider's key is another key");
        assertEquals(List.of("trip-1", "trip-2"), List.copyOf(rides.trips().keySet()));
    }
}
