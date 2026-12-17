package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import com.tutorials.ridesharing.region.CityRegionMap;
import com.tutorials.ridesharing.region.ReplicatedTripStore;
import com.tutorials.ridesharing.support.ManualClock;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Duration;
import java.time.Instant;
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
}
