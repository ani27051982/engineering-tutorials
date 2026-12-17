package regression;

import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.dispatch.Match;
import com.tutorials.ridesharing.geo.BoundingBox;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.index.NearbyDriver;
import com.tutorials.ridesharing.index.SearchResult;
import com.tutorials.ridesharing.pricing.FareQuote;
import com.tutorials.ridesharing.pricing.SurgePricer;
import com.tutorials.ridesharing.pricing.SurgeSnapshot;
import com.tutorials.ridesharing.support.ManualClock;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStateMachine;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Deterministic scenarios behind the golden files in {@code tests/regression/golden/}.
 *
 * <p>{@link GoldenFileGenerator} writes each scenario's output to
 * {@code golden/<name>.json} ({@code make golden}); {@link GoldenFilesTest}
 * recomputes it and compares. Everything is deterministic: the clock is a
 * {@link ManualClock} moved explicitly, trip ids are sequential and nothing is random.
 *
 * <p>The geohash file doubles as a compatibility check: if encoding changed, every
 * stored driver cell and surge zone would silently mean a different place.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    static final Instant START = Instant.parse("2026-05-01T08:00:00Z");

    /** In cell u33dc0, 15 m south of its north edge: the edge case in the nearest search. */
    static final GeoPoint PICKUP = new GeoPoint(52.5200, 13.4050);

    /** A dropoff 5.6 km north (a typical short city trip). */
    static final GeoPoint DROPOFF = new GeoPoint(52.5700, 13.4050);

    /** Drivers around the pickup used by the search and matching scenarios. */
    static final Map<String, GeoPoint> DRIVERS = drivers();

    private GoldenScenarios() {
    }

    private static Map<String, GeoPoint> drivers() {
        Map<String, GeoPoint> d = new LinkedHashMap<>();
        d.put("d1", new GeoPoint(52.5160, 13.4060)); // same cell as the pickup, 449 m south
        d.put("d2", new GeoPoint(52.5204, 13.4055)); // just over the north edge (cell u33dc1), 55 m
        d.put("d3", new GeoPoint(52.5185, 13.4120)); // same cell, 501 m east
        d.put("d4", new GeoPoint(52.5250, 13.3990)); // north-west neighbour cell, 687 m
        d.put("d5", new GeoPoint(52.5300, 13.4200)); // two cells out, 1.5 km
        d.put("d6", new GeoPoint(52.5500, 13.4050)); // 3.3 km
        return d;
    }

    /** @return scenario name to a supplier of its JSON-able output, in a stable order */
    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> scenarios = new LinkedHashMap<>();
        scenarios.put("geohash", GoldenScenarios::geohash);
        scenarios.put("nearest_search", GoldenScenarios::nearestSearch);
        scenarios.put("matching", GoldenScenarios::matching);
        scenarios.put("trip_lifecycle", GoldenScenarios::tripLifecycle);
        scenarios.put("surge_pricing", GoldenScenarios::surgePricing);
        scenarios.putAll(AdvancedGoldenScenarios.all());
        return scenarios;
    }

    /** Encodings of a few well-known places, the precision table and one cell's neighbours. */
    static Object geohash() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, GeoPoint> places = new LinkedHashMap<>();
        places.put("berlin_pickup", PICKUP);
        places.put("reference_jutland", new GeoPoint(57.64911, 10.40744));
        places.put("reference_spain", new GeoPoint(42.6, -5.6));
        places.put("new_york", new GeoPoint(40.7580, -73.9855));
        places.put("sydney", new GeoPoint(-33.8688, 151.2093));
        Map<String, Object> encoded = new LinkedHashMap<>();
        places.forEach((name, p) -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("lat", p.lat());
            e.put("lon", p.lon());
            for (int precision : new int[] {5, 6, 7, 11}) {
                e.put("p" + precision, Geohash.encode(p, precision));
            }
            encoded.put(name, e);
        });
        out.put("encoded", encoded);

        List<Object> precisions = new ArrayList<>();
        String full = Geohash.encode(PICKUP, 9);
        for (int precision = 1; precision <= 9; precision++) {
            String cell = full.substring(0, precision);
            long[] size = Geohash.cellSizeMetres(cell);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("precision", precision);
            row.put("cell", cell);
            row.put("height_m", size[0]);
            row.put("width_m", size[1]);
            precisions.add(row);
        }
        out.put("cell_sizes_at_pickup", precisions);

        String cell = Geohash.encode(PICKUP, 6);
        BoundingBox box = Geohash.decode(cell);
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("cell", cell);
        c.put("min_lat", box.minLat());
        c.put("min_lon", box.minLon());
        c.put("max_lat", box.maxLat());
        c.put("max_lon", box.maxLon());
        c.put("neighbours", Geohash.neighbours(cell));
        out.put("pickup_cell", c);
        return out;
    }

    /** Nearest-k answers around a pickup next to a cell edge, and what stopping early would return. */
    static Object nearestSearch() {
        DriverIndex index = new DriverIndex(6);
        DRIVERS.forEach(index::upsert);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> cells = new LinkedHashMap<>();
        DRIVERS.keySet().forEach(id -> cells.put(id, index.cellOf(id).orElseThrow()));
        out.put("pickup", List.of(PICKUP.lat(), PICKUP.lon()));
        out.put("pickup_cell", Geohash.encode(PICKUP, 6));
        Map<String, Object> locations = new LinkedHashMap<>();
        DRIVERS.forEach((id, p) -> locations.put(id, List.of(p.lat(), p.lon())));
        out.put("driver_locations", locations);
        out.put("driver_cells", cells);
        Map<String, Object> distances = new LinkedHashMap<>();
        index.nearest(PICKUP, DRIVERS.size(), id -> true, 100_000).drivers()
                .forEach(d -> distances.put(d.driverId(), d.distanceMetres()));
        out.put("distances_m", distances);

        Map<String, Object> queries = new LinkedHashMap<>();
        for (int k : new int[] {1, 3, 5}) {
            SearchResult r = index.nearest(PICKUP, k, id -> true, 5_000);
            queries.put("k" + k, searchJson(r));
        }
        out.put("queries", queries);

        // The bug the ring-by-ring stopping rule prevents: stop after the first ring that
        // holds k drivers. For k = 1 that is the pickup's own cell, which holds only d1.
        String own = Geohash.encode(PICKUP, 6);
        List<NearbyDriver> ownCell = index.nearest(PICKUP, DRIVERS.size(), id -> true, 100_000).drivers().stream()
                .filter(d -> Geohash.encode(d.location(), 6).equals(own))
                .sorted(Comparator.comparingLong(NearbyDriver::distanceMetres))
                .toList();
        Map<String, Object> naive = new LinkedHashMap<>();
        naive.put("driver", ownCell.getFirst().driverId());
        naive.put("distance_m", ownCell.getFirst().distanceMetres());
        out.put("naive_k1_own_cell_only", naive);
        return out;
    }

    /** Three riders, six drivers: nearest available wins, a decline re-matches, reservations hold. */
    static Object matching() {
        ManualClock clock = new ManualClock(START);
        RideService rides = new RideService(clock);
        DRIVERS.forEach(rides::updateLocation);
        List<Object> steps = new ArrayList<>();
        GeoPoint[] pickups = {PICKUP, new GeoPoint(52.5195, 13.4060), new GeoPoint(52.5190, 13.4100)};
        for (int i = 0; i < pickups.length; i++) {
            clock.advance(Duration.ofSeconds(10));
            Trip t = rides.requestRide("r" + (i + 1), pickups[i], DROPOFF);
            steps.add(tripStep("request r" + (i + 1), t));
        }
        clock.advance(Duration.ofSeconds(10));
        Trip declined = rides.decline("trip-2", rides.trip("trip-2").driverId());
        steps.add(tripStep("decline trip-2", declined));
        clock.advance(Duration.ofSeconds(10));
        Trip cancelled = rides.cancel("trip-1", "rider changed plans");
        steps.add(tripStep("cancel trip-1", cancelled));
        clock.advance(Duration.ofSeconds(10));
        Trip fourth = rides.requestRide("r4", PICKUP, DROPOFF);
        steps.add(tripStep("request r4", fourth));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("steps", steps);
        Map<String, Object> statuses = new LinkedHashMap<>();
        rides.drivers().forEach((id, s) -> statuses.put(id, s.name()));
        out.put("driver_status_after", statuses);
        Match m = rides.rematch(rides.requestRide("r5", new GeoPoint(52.6500, 13.4050), DROPOFF).id())
                .orElse(null);
        out.put("rider_out_of_range_matched", m != null);
        return out;
    }

    /** One complete trip, one cancelled after matching, and every illegal move attempted. */
    static Object tripLifecycle() {
        ManualClock clock = new ManualClock(START);
        RideService rides = new RideService(clock);
        rides.updateLocation("d1", new GeoPoint(52.5160, 13.4060));
        rides.updateLocation("d2", new GeoPoint(52.5250, 13.3990));
        Map<String, Object> out = new LinkedHashMap<>();

        Map<String, Object> table = new LinkedHashMap<>();
        for (TripStatus s : TripStatus.values()) {
            table.put(s.name(), TripStateMachine.next(s).stream().map(Enum::name).sorted().toList());
        }
        out.put("allowed", table);

        List<Object> attempts = new ArrayList<>();
        Trip trip = rides.requestRide("r1", PICKUP, DROPOFF);
        String driver = trip.driverId();
        attempts.add(attempt("start before arriving", () -> rides.start(trip.id(), driver)));
        attempts.add(attempt("wrong driver arrives", () -> rides.arrive(trip.id(), "d2")));
        clock.advance(Duration.ofSeconds(trip.etaSeconds()));
        attempts.add(attempt("arrive", () -> rides.arrive(trip.id(), driver)));
        clock.advance(Duration.ofSeconds(60));
        attempts.add(attempt("start", () -> rides.start(trip.id(), driver)));
        attempts.add(attempt("cancel during the ride", () -> rides.cancel(trip.id(), "rider")));
        clock.advance(Duration.ofSeconds(trip.quote().durationSeconds()));
        attempts.add(attempt("complete", () -> rides.complete(trip.id(), driver)));
        attempts.add(attempt("complete again (retry)", () -> rides.complete(trip.id(), driver)));
        out.put("attempts", attempts);
        out.put("history", history(trip));
        out.put("fare_cents", trip.quote().totalCents());
        out.put("driver_after_complete", rides.driverStatus(driver).name());

        Trip second = rides.requestRide("r2", PICKUP, DROPOFF);
        String held = second.driverId();
        clock.advance(Duration.ofSeconds(30));
        rides.cancel(second.id(), "rider changed plans");
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("driver", held);
        c.put("history", history(second));
        c.put("driver_after_cancel", rides.driverStatus(held).name());
        out.put("cancel_after_match", c);
        return out;
    }

    /** The multiplier table, then a surge zone filling up with requests and emptying again. */
    static Object surgePricing() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Object> table = new ArrayList<>();
        long[][] pairs = {{0, 5}, {4, 5}, {5, 5}, {6, 4}, {8, 4}, {10, 4}, {12, 4}, {20, 4}, {3, 0}};
        for (long[] p : pairs) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("demand", p[0]);
            row.put("supply", p[1]);
            row.put("surge_percent", SurgePricer.multiplierPercent(p[0], p[1], SurgePricer.DEFAULT_CAP_PERCENT));
            table.add(row);
        }
        out.put("multiplier_table", table);

        ManualClock clock = new ManualClock(START);
        RideService rides = new RideService(clock);
        String zone = Geohash.encode(PICKUP, 5);
        // Six drivers inside the zone, all available.
        double[][] spots = {{52.5160, 13.4060}, {52.5204, 13.4055}, {52.5185, 13.4120}, {52.5170, 13.4150},
                {52.5300, 13.4200}, {52.5500, 13.4050}};
        for (int i = 0; i < spots.length; i++) {
            rides.updateLocation("z" + (i + 1), new GeoPoint(spots[i][0], spots[i][1]));
        }
        List<Object> timeline = new ArrayList<>();
        timeline.add(surgeStep(rides, zone, 0, "6 drivers, no requests"));
        // A concert ends: 8 requests in two minutes. Each request also takes a driver while
        // drivers last, so supply falls as demand rises.
        for (int i = 1; i <= 8; i++) {
            clock.advance(Duration.ofSeconds(15));
            rides.requestRide("fan-" + i, new GeoPoint(52.5190 + i * 0.0001, 13.4050), DROPOFF);
            if (i == 2 || i == 4 || i == 6 || i == 8) {
                timeline.add(surgeStep(rides, zone, Duration.between(START, clock.instant()).toSeconds(),
                        "after request " + i));
            }
        }
        // Two drivers finish elsewhere and come online in the zone.
        rides.updateLocation("z7", new GeoPoint(52.5170, 13.4300));
        rides.updateLocation("z8", new GeoPoint(52.5230, 13.4100));
        timeline.add(surgeStep(rides, zone, Duration.between(START, clock.instant()).toSeconds(),
                "2 more drivers online"));
        clock.advance(Duration.ofMinutes(5));
        timeline.add(surgeStep(rides, zone, Duration.between(START, clock.instant()).toSeconds(),
                "5 min later: window empty"));
        out.put("zone", zone);
        out.put("timeline", timeline);
        return out;
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Object> surgeStep(RideService rides, String zone, long t, String label) {
        SurgeSnapshot s = rides.surge(zone);
        FareQuote q = rides.quote(PICKUP, DROPOFF);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t_s", t);
        m.put("event", label);
        m.put("demand", s.demand());
        m.put("supply", s.supply());
        m.put("surge_percent", s.surgePercent());
        m.put("quote_cents", q.totalCents());
        return m;
    }

    private static Map<String, Object> searchJson(SearchResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("drivers", r.drivers().stream().map(NearbyDriver::driverId).toList());
        m.put("distances_m", r.drivers().stream().map(NearbyDriver::distanceMetres).toList());
        m.put("rings", r.rings());
        m.put("cells_scanned", r.cellsScanned());
        return m;
    }

    private static Map<String, Object> tripStep(String label, Trip t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", label);
        m.put("trip", t.id());
        m.put("status", t.status().name());
        m.put("driver", t.driverId());
        m.put("driver_distance_m", t.driverDistanceMetres());
        m.put("eta_s", t.etaSeconds());
        m.put("declined_by", List.copyOf(new java.util.TreeSet<>(t.declinedBy())));
        m.put("fare_cents", t.quote().totalCents());
        m.put("surge_percent", t.quote().surgePercent());
        return m;
    }

    private static List<Object> history(Trip t) {
        List<Object> h = new ArrayList<>();
        for (Trip.Transition tr : t.history()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("status", tr.status().name());
            m.put("t_s", Duration.between(START, tr.at()).toSeconds());
            m.put("note", tr.note());
            h.add(m);
        }
        return h;
    }

    private static Map<String, Object> attempt(String label, Supplier<Trip> action) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", label);
        try {
            Trip t = action.get();
            m.put("outcome", "ok");
            m.put("status", t.status().name());
        } catch (RuntimeException e) {
            m.put("outcome", "rejected");
            m.put("error", e.getClass().getSimpleName());
        }
        return m;
    }
}
