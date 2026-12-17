package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.dispatch.Dispatcher;
import com.tutorials.ridesharing.dispatch.DriverRegistry;
import com.tutorials.ridesharing.dispatch.DriverStatus;
import com.tutorials.ridesharing.dispatch.EtaEstimator;
import com.tutorials.ridesharing.dispatch.Match;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.pricing.FareQuote;
import com.tutorials.ridesharing.support.ManualClock;
import com.tutorials.ridesharing.trip.IllegalTransitionException;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 3: matching a trip to the nearest available driver, with ETA and
 * reservation.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DispatcherTest {

    private static final GeoPoint PICKUP = new GeoPoint(52.5200, 13.4050);
    private static final FareQuote QUOTE = new FareQuote("u33dc", 5559, 7782, 934, 250, 933, 467, 100, 1650);

    private final ManualClock clock = new ManualClock(Instant.parse("2026-05-01T08:00:00Z"));
    private final DriverIndex index = new DriverIndex(6);
    private final DriverRegistry registry = new DriverRegistry();
    private final Dispatcher dispatcher = new Dispatcher(index, registry, EtaEstimator.CITY, clock, 3, 2_000);

    private void driver(String id, double lat, double lon) {
        index.upsert(id, new GeoPoint(lat, lon));
        registry.online(id);
    }

    private Trip trip(String id) {
        return new Trip(id, "r-" + id, PICKUP, new GeoPoint(52.57, 13.405), QUOTE, clock.instant());
    }

    @Test
    void reservesTheNearestDriverAndRecordsTheEta() {
        driver("near", 52.5204, 13.4055);
        driver("far", 52.5160, 13.4060);
        Trip t = trip("trip-1");
        Match m = dispatcher.match(t).orElseThrow();
        assertEquals("near", m.driverId());
        assertEquals(55, m.distanceMetres());
        assertEquals(10, m.etaSeconds());
        assertEquals(1, m.reserveAttempts());
        assertEquals(TripStatus.MATCHED, t.status());
        assertEquals(DriverStatus.RESERVED, registry.status("near"));
        assertEquals("trip-1", registry.tripOf("near").orElseThrow());
    }

    @Test
    void aReservedDriverIsNotOfferedToTheNextRider() {
        driver("near", 52.5204, 13.4055);
        driver("far", 52.5160, 13.4060);
        dispatcher.match(trip("trip-1"));
        assertEquals("far", dispatcher.match(trip("trip-2")).orElseThrow().driverId());
        assertTrue(dispatcher.match(trip("trip-3")).isEmpty(), "nobody left");
    }

    @Test
    void driversBeyondThePickupLimitAreIgnored() {
        driver("too-far", 52.5500, 13.4050); // 3.3 km, limit 2 km
        Trip t = trip("trip-1");
        assertTrue(dispatcher.match(t).isEmpty());
        assertEquals(TripStatus.REQUESTED, t.status());
        assertEquals(DriverStatus.AVAILABLE, registry.status("too-far"));
    }

    @Test
    void onlyARequestedTripCanBeMatched() {
        driver("near", 52.5204, 13.4055);
        Trip t = trip("trip-1");
        t.moveTo(TripStatus.CANCELLED, clock.instant(), "rider");
        assertThrows(IllegalTransitionException.class, () -> dispatcher.match(t));
        assertEquals(DriverStatus.AVAILABLE, registry.status("near"));
        assertThrows(IllegalArgumentException.class,
                () -> new Dispatcher(index, registry, EtaEstimator.CITY, clock, 0, 1_000));
    }
}
