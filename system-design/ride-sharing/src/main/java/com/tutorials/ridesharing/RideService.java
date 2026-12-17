package com.tutorials.ridesharing;

import com.tutorials.ridesharing.dispatch.Dispatcher;
import com.tutorials.ridesharing.dispatch.DriverRegistry;
import com.tutorials.ridesharing.dispatch.DriverStatus;
import com.tutorials.ridesharing.dispatch.EtaEstimator;
import com.tutorials.ridesharing.dispatch.Match;
import com.tutorials.ridesharing.dispatch.NotYourTripException;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.index.SearchResult;
import com.tutorials.ridesharing.pricing.FareCalculator;
import com.tutorials.ridesharing.pricing.FareQuote;
import com.tutorials.ridesharing.pricing.FareSchedule;
import com.tutorials.ridesharing.pricing.SurgePricer;
import com.tutorials.ridesharing.pricing.SurgeSnapshot;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The composition root: driver index, registry, dispatcher, surge pricer and trips,
 * all sharing one injected clock and a sequential trip-id generator.
 *
 * <p>A real system splits these into services (location, dispatch, pricing, trips) and
 * shards them by city; in one process every idea of the five examples is visible.
 *
 * @author Animesh Kumar Dubey
 */
public final class RideService {

    /**
     * Tunables, with defaults that suit a city.
     *
     * @param indexPrecision  geohash length of a driver-index bucket (6: about 1.2 x 0.6 km)
     * @param surgePrecision  geohash length of a surge zone (5: about 4.9 x 4.9 km)
     * @param candidates      nearest drivers tried per search
     * @param maxPickupMetres farthest straight-line pickup offered
     * @param demandWindow    how long a request counts as surge demand
     * @param surgeCapPercent highest surge multiplier in percent
     * @param schedule        the rate card
     * @param roads           detour factor and speed for ETAs and fares
     */
    public record Config(int indexPrecision, int surgePrecision, int candidates, long maxPickupMetres,
                         Duration demandWindow, long surgeCapPercent, FareSchedule schedule, EtaEstimator roads) {

        /** The defaults used by the application and the examples. */
        public static final Config CITY = new Config(6, 5, 5, 5_000, Duration.ofMinutes(5),
                SurgePricer.DEFAULT_CAP_PERCENT, FareSchedule.CITY, EtaEstimator.CITY);
    }

    private final Clock clock;
    private final Config config;
    private final DriverIndex index;
    private final DriverRegistry registry = new DriverRegistry();
    private final Dispatcher dispatcher;
    private final SurgePricer surge;
    private final FareCalculator fares;
    private final Map<String, Trip> trips = new ConcurrentHashMap<>();
    private final AtomicLong tripIds = new AtomicLong();
    private final Map<String, Trip> byIdempotencyKey = new ConcurrentHashMap<>();

    /**
     * @param clock injected clock
     */
    public RideService(Clock clock) {
        this(clock, Config.CITY);
    }

    /**
     * @param clock  injected clock
     * @param config tunables
     */
    public RideService(Clock clock, Config config) {
        this.clock = clock;
        this.config = config;
        this.index = new DriverIndex(config.indexPrecision());
        this.dispatcher = new Dispatcher(index, registry, config.roads(), clock, config.candidates(),
                config.maxPickupMetres());
        this.surge = new SurgePricer(clock, config.demandWindow(), config.surgeCapPercent());
        this.fares = new FareCalculator(config.schedule(), config.roads());
    }

    // ---------------------------------------------------------------- drivers

    /**
     * A driver's location ping. Puts a new or offline driver online.
     *
     * @param driverId the driver
     * @param location where it is
     * @return the driver's index cell
     */
    public String updateLocation(String driverId, GeoPoint location) {
        index.upsert(driverId, location);
        registry.online(driverId);
        return index.cellOf(driverId).orElseThrow();
    }

    /**
     * Takes a driver off the map.
     *
     * @param driverId the driver
     * @throws IllegalStateException if it holds a trip
     */
    public void goOffline(String driverId) {
        registry.offline(driverId);
        index.remove(driverId);
    }

    /**
     * @param driverId the driver
     * @return its status
     */
    public DriverStatus driverStatus(String driverId) {
        return registry.status(driverId);
    }

    /**
     * @param driverId the driver
     * @return its last location
     */
    public Optional<GeoPoint> driverLocation(String driverId) {
        return index.location(driverId);
    }

    /**
     * The k nearest available drivers (what the rider app shows as cars on the map).
     *
     * @param point where
     * @param k     how many
     * @return the search result
     */
    public SearchResult nearbyDrivers(GeoPoint point, int k) {
        return index.nearest(point, k, registry::isAvailable, config.maxPickupMetres());
    }

    // ---------------------------------------------------------------- pricing

    /**
     * Supply, demand and multiplier for a surge zone.
     *
     * @param cell a geohash of the surge precision
     * @return the snapshot
     */
    public SurgeSnapshot surge(String cell) {
        if (cell.length() != config.surgePrecision()) {
            throw new IllegalArgumentException("surge cells have " + config.surgePrecision() + " characters");
        }
        Geohash.decode(cell); // validates the characters
        long supply = index.driversIn(cell).stream().filter(registry::isAvailable).count();
        return surge.snapshot(cell, supply);
    }

    /**
     * An upfront fare with the pickup zone's current surge.
     *
     * @param pickup  start
     * @param dropoff end
     * @return the quote
     */
    public FareQuote quote(GeoPoint pickup, GeoPoint dropoff) {
        String cell = Geohash.encode(pickup, config.surgePrecision());
        return fares.quote(pickup, dropoff, cell, surge(cell).surgePercent());
    }

    // ---------------------------------------------------------------- trips

    /**
     * A rider asks for a ride: count the demand, price it, then try to match at once.
     *
     * @param riderId the rider
     * @param pickup  where
     * @param dropoff to
     * @return the trip, {@code MATCHED} if a driver was reserved, else {@code REQUESTED}
     */
    public Trip requestRide(String riderId, GeoPoint pickup, GeoPoint dropoff) {
        if (riderId == null || riderId.isBlank()) {
            throw new IllegalArgumentException("riderId is required");
        }
        // Price first, then count this request: the rider is quoted the surge they saw.
        FareQuote quote = quote(pickup, dropoff);
        surge.recordRequest(quote.surgeCell());
        Trip trip = new Trip("trip-" + tripIds.incrementAndGet(), riderId, pickup, dropoff, quote, clock.instant());
        trips.put(trip.id(), trip);
        dispatcher.match(trip);
        return trip;
    }

    /**
     * {@link #requestRide} that a client may safely retry: the first call with a given
     * rider and key creates the trip, every later call returns that same trip. Without it a
     * client whose request timed out after the server had created the trip would create a
     * second trip (and reserve a second driver) on retry.
     *
     * @param riderId        the rider
     * @param pickup         where
     * @param dropoff        to
     * @param idempotencyKey chosen by the client once per ride request, or null for none
     * @return the trip, and whether it was created by this call
     */
    public Requested requestRide(String riderId, GeoPoint pickup, GeoPoint dropoff, String idempotencyKey) {
        if (idempotencyKey == null) {
            return new Requested(requestRide(riderId, pickup, dropoff), true);
        }
        if (riderId == null || riderId.isBlank()) {
            throw new IllegalArgumentException("riderId is required");
        }
        boolean[] created = {false};
        // computeIfAbsent runs the creation at most once per key, even for concurrent retries.
        Trip trip = byIdempotencyKey.computeIfAbsent(riderId + "\u0000" + idempotencyKey, k -> {
            created[0] = true;
            return requestRide(riderId, pickup, dropoff);
        });
        return new Requested(trip, created[0]);
    }

    /**
     * The result of an idempotent request.
     *
     * @param trip    the trip
     * @param created true if this call created it, false for a replay
     */
    public record Requested(Trip trip, boolean created) {
    }

    /**
     * Tries again to find a driver for a trip still in {@code REQUESTED}.
     *
     * @param tripId the trip
     * @return the match, if one was made
     */
    public Optional<Match> rematch(String tripId) {
        return dispatcher.match(trip(tripId));
    }

    /**
     * The reserved driver declines: back to {@code REQUESTED}, the driver is freed and
     * remembered, and the next nearest driver is tried.
     *
     * @param tripId   the trip
     * @param driverId the driver declining
     * @return the trip after re-matching
     */
    public Trip decline(String tripId, String driverId) {
        Trip trip = trip(tripId);
        requireDriver(trip, driverId);
        trip.moveTo(TripStatus.REQUESTED, clock.instant(), "declined by " + driverId);
        trip.addDecline(driverId);
        trip.setDriver(null, 0, 0);
        registry.release(driverId, tripId);
        dispatcher.match(trip);
        return trip;
    }

    /**
     * The driver is at the pickup.
     *
     * @param tripId   the trip
     * @param driverId its driver
     * @return the trip
     */
    public Trip arrive(String tripId, String driverId) {
        Trip trip = trip(tripId);
        requireDriver(trip, driverId);
        trip.moveTo(TripStatus.ARRIVED, clock.instant(), driverId);
        return trip;
    }

    /**
     * The rider got in.
     *
     * @param tripId   the trip
     * @param driverId its driver
     * @return the trip
     */
    public Trip start(String tripId, String driverId) {
        Trip trip = trip(tripId);
        requireDriver(trip, driverId);
        trip.moveTo(TripStatus.IN_PROGRESS, clock.instant(), driverId);
        registry.startTrip(driverId, tripId);
        return trip;
    }

    /**
     * Dropped off: the trip ends and the driver is available again.
     *
     * @param tripId   the trip
     * @param driverId its driver
     * @return the trip
     */
    public Trip complete(String tripId, String driverId) {
        Trip trip = trip(tripId);
        requireDriver(trip, driverId);
        trip.moveTo(TripStatus.COMPLETED, clock.instant(), driverId);
        registry.release(driverId, tripId);
        return trip;
    }

    /**
     * Cancels a trip that has not started, freeing its driver if it had one.
     *
     * @param tripId the trip
     * @param reason why
     * @return the trip
     */
    public Trip cancel(String tripId, String reason) {
        Trip trip = trip(tripId);
        String why = reason == null || reason.isBlank() ? "cancelled" : reason;
        trip.moveTo(TripStatus.CANCELLED, clock.instant(), why);
        trip.setCancelReason(why);
        String driver = trip.driverId();
        if (driver != null) {
            registry.release(driver, tripId);
        }
        return trip;
    }

    /**
     * @param tripId the trip
     * @return the trip
     * @throws NoSuchElementException if unknown
     */
    public Trip trip(String tripId) {
        Trip t = trips.get(tripId);
        if (t == null) {
            throw new NoSuchElementException("no trip " + tripId);
        }
        return t;
    }

    /** @return all trips by id */
    public Map<String, Trip> trips() {
        return new TreeMap<>(trips);
    }

    /** @return every driver and its status */
    public Map<String, DriverStatus> drivers() {
        return registry.snapshot();
    }

    /** @return the configuration */
    public Config config() {
        return config;
    }

    /** @return the demand counted per surge cell */
    public Map<String, Long> demandByCell() {
        return surge.demandByCell();
    }

    /** @return trips in a given status, by id */
    public List<Trip> tripsIn(TripStatus status) {
        return trips().values().stream().filter(t -> t.status() == status).toList();
    }

    private static void requireDriver(Trip trip, String driverId) {
        if (driverId == null || !driverId.equals(trip.driverId())) {
            throw new NotYourTripException(trip.id(), driverId);
        }
    }
}
