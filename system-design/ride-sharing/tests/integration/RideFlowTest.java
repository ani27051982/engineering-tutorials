package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.dispatch.DriverStatus;
import com.tutorials.ridesharing.dispatch.NotYourTripException;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.pricing.FareQuote;
import com.tutorials.ridesharing.support.ManualClock;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The five examples together: index + dispatch + trip state machine + surge
 * pricing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class RideFlowTest {

    private static final GeoPoint PICKUP = new GeoPoint(52.5200, 13.4050);
    private static final GeoPoint DROPOFF = new GeoPoint(52.5700, 13.4050);

    private final ManualClock clock = new ManualClock(Instant.parse("2026-05-01T08:00:00Z"));
    private final RideService rides = new RideService(clock);

    @Test
    void fullTripFromRequestToCompletion() {
        rides.updateLocation("d1", new GeoPoint(52.5160, 13.4060));
        rides.updateLocation("d2", new GeoPoint(52.5204, 13.4055));
        Trip trip = rides.requestRide("r1", PICKUP, DROPOFF);
        assertEquals(TripStatus.MATCHED, trip.status());
        assertEquals("d2", trip.driverId(), "nearest, even though it is in the neighbouring cell");
        assertEquals(55, trip.driverDistanceMetres());
        assertEquals(10, trip.etaSeconds(), "55 m x 1.4 at 30 km/h, rounded up");
        assertEquals(DriverStatus.RESERVED, rides.driverStatus("d2"));
        assertThrows(NotYourTripException.class, () -> rides.arrive(trip.id(), "d1"));

        clock.advance(Duration.ofSeconds(trip.etaSeconds()));
        rides.arrive(trip.id(), "d2");
        rides.start(trip.id(), "d2");
        assertEquals(DriverStatus.ON_TRIP, rides.driverStatus("d2"));
        clock.advance(Duration.ofSeconds(trip.quote().durationSeconds()));
        rides.complete(trip.id(), "d2");
        assertEquals(DriverStatus.AVAILABLE, rides.driverStatus("d2"));
        assertEquals(1_650, trip.quote().totalCents(), "upfront price is what the rider pays");
        assertEquals(List.of(TripStatus.REQUESTED, TripStatus.MATCHED, TripStatus.ARRIVED, TripStatus.IN_PROGRESS,
                TripStatus.COMPLETED), trip.history().stream().map(Trip.Transition::status).toList());
    }

    @Test
    void declineMovesTheTripToTheNextNearestDriver() {
        rides.updateLocation("d1", new GeoPoint(52.5160, 13.4060));
        rides.updateLocation("d2", new GeoPoint(52.5204, 13.4055));
        Trip trip = rides.requestRide("r1", PICKUP, DROPOFF);
        rides.decline(trip.id(), "d2");
        assertEquals("d1", trip.driverId());
        assertEquals(449, trip.driverDistanceMetres());
        assertEquals(DriverStatus.AVAILABLE, rides.driverStatus("d2"));
        assertEquals(List.of(TripStatus.REQUESTED, TripStatus.MATCHED, TripStatus.REQUESTED, TripStatus.MATCHED),
                trip.history().stream().map(Trip.Transition::status).toList());
    }

    @Test
    void noDriverNearbyLeavesTheTripRequestedUntilOneAppears() {
        rides.updateLocation("far", new GeoPoint(52.6200, 13.4050)); // 11 km: beyond the 5 km pickup limit
        Trip trip = rides.requestRide("r1", PICKUP, DROPOFF);
        assertEquals(TripStatus.REQUESTED, trip.status());
        assertTrue(rides.rematch(trip.id()).isEmpty());
        rides.updateLocation("far", new GeoPoint(52.5300, 13.4050));
        assertEquals("far", rides.rematch(trip.id()).orElseThrow().driverId());
        assertEquals(TripStatus.MATCHED, trip.status());
    }

    @Test
    void demandRaisesTheQuoteAndFadesWithTheWindow() {
        for (int i = 0; i < 2; i++) {
            rides.updateLocation("d" + i, new GeoPoint(52.5250 + i * 0.001, 13.4100));
        }
        FareQuote calm = rides.quote(PICKUP, DROPOFF);
        assertEquals(100, calm.surgePercent());
        for (int i = 0; i < 6; i++) {
            rides.requestRide("r" + i, PICKUP, DROPOFF); // the first two take the drivers
        }
        FareQuote busy = rides.quote(PICKUP, DROPOFF);
        assertEquals(300, busy.surgePercent(), "6 requests, no free driver left: capped");
        assertEquals(calm.totalCents() * 3, busy.totalCents());
        clock.advance(Duration.ofMinutes(5));
        assertEquals(100, rides.quote(PICKUP, DROPOFF).surgePercent());
        assertEquals(4, rides.tripsIn(TripStatus.REQUESTED).size());
    }

    @Test
    void offlineDriversAreNotMatchedAndBusyOnesCannotLeave() {
        rides.updateLocation("d1", new GeoPoint(52.5201, 13.4050));
        rides.updateLocation("d2", new GeoPoint(52.5210, 13.4050));
        rides.goOffline("d1");
        Trip trip = rides.requestRide("r1", PICKUP, DROPOFF);
        assertEquals("d2", trip.driverId());
        assertThrows(IllegalStateException.class, () -> rides.goOffline("d2"));
        assertEquals(0, rides.nearbyDrivers(PICKUP, 5).drivers().size(), "d1 offline, d2 reserved");
        assertEquals(DriverStatus.OFFLINE, rides.driverStatus("d1"));
    }
}
