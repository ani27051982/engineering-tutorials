package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.dispatch.DriverRegistry;
import com.tutorials.ridesharing.dispatch.DriverStatus;
import com.tutorials.ridesharing.dispatch.NotYourTripException;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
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

    /**
     * A clock that runs one action, once, when the service reads the time and a condition
     * holds: a second request that arrives exactly in the middle of the first one.
     */
    private static final class InterruptingClock extends Clock {
        private final Clock time;
        private BooleanSupplier when = () -> false;
        private Runnable action;

        InterruptingClock(Clock time) {
            this.time = time;
        }

        void once(BooleanSupplier condition, Runnable then) {
            when = condition;
            action = then;
        }

        @Override
        public Instant instant() {
            if (action != null && when.getAsBoolean()) {
                Runnable now = action;
                action = null;
                now.run();
            }
            return time.instant();
        }

        @Override
        public ZoneId getZone() {
            return time.getZone();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private static long held(RideService service) {
        return service.drivers().values().stream().filter(s -> s != DriverStatus.AVAILABLE).count();
    }

    /**
     * Bug: two matches of one trip at the same moment (a double-tapped rematch) each reserved
     * a driver. The one that came second failed, and while cleaning up it cleared the driver
     * the first one had recorded: a matched trip without a driver, and a driver reserved for ever.
     */
    @Test
    void bugSecondMatchOfOneTripErasedTheFirstMatchsDriver() {
        InterruptingClock c = new InterruptingClock(clock);
        RideService service = new RideService(c);
        Trip trip = service.requestRide("r1", PICKUP, DROPOFF); // nobody online yet
        service.updateLocation("near", new GeoPoint(52.5201, 13.4050));
        service.updateLocation("far", new GeoPoint(52.5250, 13.4050));
        c.once(() -> held(service) == 1, () -> service.rematch(trip.id()));
        assertThrows(IllegalTransitionException.class, () -> service.rematch(trip.id()));
        assertEquals(TripStatus.MATCHED, trip.status());
        assertEquals("far", trip.driverId(), "the match that finished keeps its driver");
        assertEquals(DriverStatus.AVAILABLE, service.driverStatus("near"), "the overtaken one frees its own");
        service.cancel(trip.id(), "changed plans");
        assertEquals(0, held(service), "a cancelled trip keeps no driver");
    }

    /**
     * Bug: decline checked the driver first and changed the trip afterwards. A retry of the
     * decline that ran in between had already given the trip the next driver; the first copy
     * then cleared that driver without releasing it.
     */
    @Test
    void bugRepeatedDeclineLeftTheNextDriverReservedForEver() {
        InterruptingClock c = new InterruptingClock(clock);
        RideService service = new RideService(c);
        service.updateLocation("d1", new GeoPoint(52.5201, 13.4050));
        service.updateLocation("d2", new GeoPoint(52.5250, 13.4050));
        service.updateLocation("d3", new GeoPoint(52.5300, 13.4050));
        Trip trip = service.requestRide("r1", PICKUP, DROPOFF);
        c.once(() -> true, () -> service.decline(trip.id(), "d1"));
        assertThrows(NotYourTripException.class, () -> service.decline(trip.id(), "d1"));
        assertEquals("d2", trip.driverId());
        assertEquals(1, held(service), "one trip holds one driver");
    }

    /**
     * Bug: a trip cancelled while its first match was running made the request fail after the
     * trip existed, so its idempotency key was not remembered and a retry made a second trip.
     */
    @Test
    void bugTripCancelledDuringItsFirstMatchWasCreatedAgainOnRetry() {
        InterruptingClock c = new InterruptingClock(clock);
        RideService service = new RideService(c);
        service.updateLocation("d1", new GeoPoint(52.5201, 13.4050));
        c.once(() -> held(service) == 1, () -> service.cancel("trip-1", "changed plans"));
        Trip first = service.requestRide("r1", PICKUP, DROPOFF, "key-1").trip();
        assertEquals(TripStatus.CANCELLED, first.status());
        assertSame(first, service.requestRide("r1", PICKUP, DROPOFF, "key-1").trip());
        assertEquals(1, service.trips().size());
        assertEquals(0, held(service));
    }

    /** Bug: trips and idempotency keys were never removed, so memory grew with every request ever made. */
    @Test
    void bugEveryTripAndKeyWasKeptForEver() {
        rides.updateLocation("d1", new GeoPoint(52.5201, 13.4050));
        Trip driving = rides.requestRide("r0", PICKUP, DROPOFF, "key-0").trip();
        rides.arrive(driving.id(), "d1");
        for (int i = 1; i <= 50; i++) {
            Trip t = rides.requestRide("r" + i, PICKUP, DROPOFF, "key-" + i).trip();
            if (i % 2 == 0) {
                rides.cancel(t.id(), "changed plans"); // the others wait and never find a driver
            }
        }
        clock.advance(RideService.RETENTION.minusSeconds(1));
        assertFalse(rides.requestRide("r1", PICKUP, DROPOFF, "key-1").created(), "a retry within 24 hours");
        assertEquals(51, rides.trips().size());
        clock.advance(Duration.ofSeconds(1));
        assertTrue(rides.requestRide("r1", PICKUP, DROPOFF, "key-1").created(), "after 24 hours a new ride");
        assertEquals(2, rides.trips().size(), "the new trip and the one its driver still holds");
        assertSame(driving, rides.requestRide("r0", PICKUP, DROPOFF, "key-0").trip());
        assertEquals(DriverStatus.RESERVED, rides.driverStatus("d1"));
    }

    /** Bug: a zone with one request stayed in memory until somebody asked for its surge again. */
    @Test
    void bugSurgeKeptEveryZoneEverRequested() {
        SurgePricer pricer = new SurgePricer(clock, Duration.ofMinutes(5), 300);
        for (int i = 0; i < 300; i++) {
            pricer.recordRequest("zone-" + i);
        }
        clock.advance(Duration.ofMinutes(5));
        pricer.recordRequest("u33dc");
        assertEquals(1, pricer.trackedCells());
    }

    /**
     * Bug: the search stopped after 50 rings whatever the cell size. With precision 7 that is
     * about 4.6 km, so a driver 4.9 km away was missed although the limit was 5 km.
     */
    @Test
    void bugSearchWithSmallCellsMissedDriversWithinTheLimit() {
        DriverIndex index = new DriverIndex(7);
        index.upsert("west", new GeoPoint(52.52, 13.3326));
        index.upsert("too-far", new GeoPoint(52.52, 13.3300));
        List<NearbyDriver> found = index.nearest(PICKUP, 3, id -> true, 5_000).drivers();
        assertEquals(List.of("west"), found.stream().map(NearbyDriver::driverId).toList());
        assertTrue(found.getFirst().distanceMetres() > 4_800);
    }
}
