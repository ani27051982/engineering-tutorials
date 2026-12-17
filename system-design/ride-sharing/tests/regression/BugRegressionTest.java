package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.dispatch.DriverRegistry;
import com.tutorials.ridesharing.dispatch.DriverStatus;
import com.tutorials.ridesharing.geo.Distance;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.index.NearbyDriver;
import com.tutorials.ridesharing.pricing.SurgePricer;
import com.tutorials.ridesharing.support.ManualClock;
import com.tutorials.ridesharing.trip.IllegalTransitionException;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions: each test guards against one bug that is easy to
 * reintroduce.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static final GeoPoint PICKUP = GoldenScenarios.PICKUP;
    private static final GeoPoint DROPOFF = GoldenScenarios.DROPOFF;

    private final ManualClock clock = new ManualClock(Instant.parse("2026-05-01T08:00:00Z"));
    private final RideService rides = new RideService(clock);

    /**
     * Bug: the search stopped at the first ring that held k drivers. The pickup sits 15 m
     * from its cell's north edge; the driver in its own cell is 449 m away, the one just
     * across the edge 55 m. Stopping after ring 0 returned the far one.
     */
    @Test
    void nearestSearchLooksAcrossTheCellEdgeBeforeStopping() {
        DriverIndex index = new DriverIndex(6);
        index.upsert("own-cell", new GeoPoint(52.5160, 13.4060));
        index.upsert("over-the-edge", new GeoPoint(52.5204, 13.4055));
        List<NearbyDriver> best = index.nearest(PICKUP, 1, id -> true, 5_000).drivers();
        assertEquals("over-the-edge", best.getFirst().driverId());
        assertEquals(55, best.getFirst().distanceMetres());
    }

    /**
     * Bug: dispatch checked "is the driver available?" and then, separately, marked it
     * reserved. Two riders searching at the same moment both saw it available and both
     * got it. The reservation must be one atomic compare-and-set.
     */
    @Test
    void ridersRacingForTheSameDriversNeverShareOne() throws Exception {
        for (int i = 0; i < 4; i++) {
            rides.updateLocation("d" + i, new GeoPoint(52.5195 + i * 0.0002, 13.4050));
        }
        int riders = 12;
        ExecutorService pool = Executors.newFixedThreadPool(riders);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Trip>> results = new ArrayList<>();
        try {
            for (int r = 0; r < riders; r++) {
                String rider = "r" + r;
                Callable<Trip> request = () -> {
                    go.await();
                    return rides.requestRide(rider, PICKUP, DROPOFF);
                };
                results.add(pool.submit(request));
            }
            go.countDown();
            Set<String> drivers = new HashSet<>();
            int matched = 0;
            for (Future<Trip> f : results) {
                Trip t = f.get();
                if (t.status() == TripStatus.MATCHED) {
                    matched++;
                    assertTrue(drivers.add(t.driverId()), t.driverId() + " was given to two riders");
                }
            }
            assertEquals(4, matched, "every driver used exactly once, the other riders wait");
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Bug: the integer square root fixed up its estimate with {@code (r + 1) * (r + 1) <= n};
     * near {@code Long.MAX_VALUE} the square overflows to a negative number, the condition
     * stays true and the loop never ends.
     */
    @Test
    void integerSquareRootOfHugeValuesTerminates() {
        long r = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> Distance.isqrt(Long.MAX_VALUE));
        assertEquals(3_037_000_499L, r);
        assertEquals(3_037_000_499L, Distance.isqrt(3_037_000_499L * 3_037_000_499L));
    }

    /**
     * Bug: moving a driver added it to the new cell without removing it from the old one,
     * so searches found ghosts at old positions (and the same driver twice).
     */
    @Test
    void driverWhoMovedIsNotFoundInItsOldCell() {
        DriverIndex index = new DriverIndex(6);
        index.upsert("d1", PICKUP);
        index.upsert("d1", new GeoPoint(52.5500, 13.4050));
        assertEquals(List.of(), index.driversIn("u33dc0"));
        assertEquals(1, index.nearest(PICKUP, 5, id -> true, 10_000).drivers().size());
    }

    /** Bug: after a decline, the re-match offered the same (still nearest) driver again. */
    @Test
    void declinedDriverIsNotOfferedTheSameTripAgain() {
        rides.updateLocation("near", new GeoPoint(52.5201, 13.4050));
        rides.updateLocation("far", new GeoPoint(52.5250, 13.4050));
        Trip trip = rides.requestRide("r1", PICKUP, DROPOFF);
        assertEquals("near", trip.driverId());
        rides.decline(trip.id(), "near");
        assertEquals("far", trip.driverId());
        rides.decline(trip.id(), "far");
        assertEquals(TripStatus.REQUESTED, trip.status(), "nobody left who has not declined");
        assertEquals(DriverStatus.AVAILABLE, rides.driverStatus("near"));
    }

    /**
     * Bug: a retried "complete" (the driver app timed out and sent it again) ran the
     * completion twice: the driver was released twice and the fare could be charged twice.
     */
    @Test
    void completingATripTwiceIsRejected() {
        rides.updateLocation("d1", new GeoPoint(52.5201, 13.4050));
        Trip trip = rides.requestRide("r1", PICKUP, DROPOFF);
        rides.arrive(trip.id(), "d1");
        rides.start(trip.id(), "d1");
        rides.complete(trip.id(), "d1");
        assertThrows(IllegalTransitionException.class, () -> rides.complete(trip.id(), "d1"));
        assertEquals(5, trip.history().size());
    }

    /** Bug: cancelling a matched trip left its driver RESERVED forever. */
    @Test
    void cancelledTripReleasesItsDriver() {
        rides.updateLocation("d1", new GeoPoint(52.5201, 13.4050));
        Trip trip = rides.requestRide("r1", PICKUP, DROPOFF);
        rides.cancel(trip.id(), "changed plans");
        assertEquals(DriverStatus.AVAILABLE, rides.driverStatus("d1"));
        Trip next = rides.requestRide("r2", PICKUP, DROPOFF);
        assertEquals("d1", next.driverId());
    }

    /**
     * Bug: release(driver) freed the driver whatever trip it held, so a late, duplicated
     * cancel for an old trip freed a driver already on a new one, who was then double-booked.
     */
    @Test
    void lateReleaseForAnOldTripDoesNotFreeADriverOnANewTrip() {
        DriverRegistry registry = new DriverRegistry();
        registry.online("d1");
        registry.tryReserve("d1", "trip-1");
        registry.release("d1", "trip-1");
        registry.tryReserve("d1", "trip-2");
        assertFalse(registry.release("d1", "trip-1"));
        assertEquals("trip-2", registry.tripOf("d1").orElseThrow());
    }

    /** Bug: a location ping from a reserved driver reset its status to AVAILABLE. */
    @Test
    void locationPingDoesNotMakeAReservedDriverAvailable() {
        rides.updateLocation("d1", new GeoPoint(52.5201, 13.4050));
        rides.requestRide("r1", PICKUP, DROPOFF);
        rides.updateLocation("d1", new GeoPoint(52.5202, 13.4050));
        assertEquals(DriverStatus.RESERVED, rides.driverStatus("d1"));
        assertEquals(TripStatus.REQUESTED, rides.requestRide("r2", PICKUP, DROPOFF).status());
    }

    /** Bug: demand / supply with no drivers threw ArithmeticException (or gave infinity). */
    @Test
    void surgeWithNoDriversIsCappedInsteadOfDividingByZero() {
        assertEquals(300, SurgePricer.multiplierPercent(7, 0, 300));
        rides.requestRide("r1", PICKUP, DROPOFF);
        assertEquals(300, rides.surge("u33dc").surgePercent());
    }

    /**
     * Bug: neighbours were computed with plain arithmetic on longitude, so the cell east
     * of 179.99 degrees became an invalid point (and an exception) instead of wrapping to
     * -180; distances across the line went the long way round the planet.
     */
    @Test
    void antimeridianIsCrossedTheShortWay() {
        String east = Geohash.encode(new GeoPoint(-17.0, 179.99), 6);
        String wrapped = Geohash.neighbour(east, 0, 1).orElseThrow();
        assertNotEquals(east.charAt(0), wrapped.charAt(0), "a different top-level cell");
        assertEquals(-180.0, Geohash.decode(wrapped).minLon(), 0.0);
        assertTrue(Distance.metres(new GeoPoint(-17, 179.999), new GeoPoint(-17, -179.999)) < 500);
    }

    /** Bug: the demand window used isBefore, so a request exactly one window old still counted. */
    @Test
    void requestExactlyOneWindowOldNoLongerCountsAsDemand() {
        SurgePricer pricer = new SurgePricer(clock, Duration.ofMinutes(5), 300);
        pricer.recordRequest("u33dc");
        clock.advance(Duration.ofMinutes(5));
        assertEquals(0, pricer.demand("u33dc"));
    }
}
