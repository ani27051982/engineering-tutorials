package regression;

import com.tutorials.ridesharing.dispatch.CityDispatcher;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Mode;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Offer;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Request;
import com.tutorials.ridesharing.dispatch.DriverLeases;
import com.tutorials.ridesharing.dispatch.EtaEstimator;
import com.tutorials.ridesharing.dispatch.EtaService;
import com.tutorials.ridesharing.dispatch.RoadGraph;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.loadtest.CitySimulation;
import com.tutorials.ridesharing.location.CellPartitionMap;
import com.tutorials.ridesharing.location.LocationIngestor;
import com.tutorials.ridesharing.outbox.NaiveTripCompletion;
import com.tutorials.ridesharing.outbox.NaiveTripCompletion.Crash;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * Deterministic scenarios of the "running it at scale" material, written to
 * {@code tests/regression/golden/} next to the five examples' files (they are registered
 * in {@link GoldenScenarios#all()}). The scaling diagram and the README tables read these
 * files.
 *
 * @author Animesh Kumar Dubey
 */
final class AdvancedGoldenScenarios {

    private static final Instant T0 = Instant.parse("2026-12-17T18:00:00Z");
    private static final GeoPoint ORIGIN = new GeoPoint(52.52, 13.40);

    private AdvancedGoldenScenarios() {
    }

    /** @return scenario name to a supplier of its JSON-able output */
    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> scenarios = new LinkedHashMap<>();
        scenarios.put("location_ingest", AdvancedGoldenScenarios::locationIngest);
        scenarios.put("dispatch", AdvancedGoldenScenarios::dispatch);
        scenarios.put("eta", AdvancedGoldenScenarios::eta);
        scenarios.put("trip_durability", AdvancedGoldenScenarios::tripDurability);
        scenarios.put("surge_smoothing", AdvancedGoldenScenarios::surgeSmoothing);
        scenarios.put("region_failover", AdvancedGoldenScenarios::regionFailover);
        scenarios.put("load_test", AdvancedGoldenScenarios::loadTest);
        return scenarios;
    }

    /** A point {@code metres} east of {@link #ORIGIN}. */
    static GeoPoint east(double metres) {
        return new GeoPoint(ORIGIN.lat(), ORIGIN.lon()
                + metres / (111_195 * StrictMath.cos(StrictMath.toRadians(ORIGIN.lat()))));
    }

    /** Ping outcomes, cross-partition ordering, TTL expiry, and a hot cell split and rebalanced. */
    static Object locationIngest() {
        Map<String, Object> out = new LinkedHashMap<>();
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 64), new DriverIndex(6),
                Duration.ofSeconds(15), clock, 2);
        GeoPoint alex = new GeoPoint(52.5219, 13.4132);
        GeoPoint zoo = new GeoPoint(52.5065, 13.3326);
        List<Map<String, Object>> pings = new ArrayList<>();
        pings.add(ping(in, "d1", alex, 1, "first ping"));
        pings.add(ping(in, "d1", new GeoPoint(52.5220, 13.4140), 2, "newer ping before the drain"));
        pings.add(ping(in, "d1", new GeoPoint(52.5219, 13.4133), 1, "older ping arrives late"));
        pings.add(ping(in, "d2", alex, 1, "second driver, same mailbox"));
        pings.add(ping(in, "d3", alex, 1, "mailbox full (capacity 2)"));
        out.put("pings", pings);
        out.put("applied", in.drainAll());
        out.put("d1At", in.index().location("d1").orElseThrow());

        // d2 drives to the zoo: the new ping goes to another partition, the old one is late.
        in.ping("d2", zoo, 3);
        in.ping("d2", alex, 2);
        in.drain(in.map().partitionOf(Geohash.encode(zoo, 6)));
        in.drain(in.map().partitionOf(Geohash.encode(alex, 6)));
        out.put("d2AfterReorderedPings", in.index().location("d2").orElseThrow());
        out.put("partitionsUsed", List.of(in.map().partitionOf(Geohash.encode(alex, 6)),
                in.map().partitionOf(Geohash.encode(zoo, 6))));

        clock.advance(Duration.ofSeconds(10));
        in.ping("d2", zoo, 4);
        in.drainAll();
        clock.advance(Duration.ofSeconds(6));
        out.put("expiredAfter16s", in.expire());
        out.put("indexSize", in.index().size());
        out.put("counters", Map.of("received", in.received(), "coalesced", in.coalesced(), "stale", in.stale(),
                "shed", in.shed(), "applied", in.applied(), "expired", in.expired()));

        // Hot cell: a stadium's base cell takes 84% of pings on 4 partitions.
        CellPartitionMap map = new CellPartitionMap(5, 4);
        Map<String, Long> load = new TreeMap<>();
        String hot = Geohash.encode(alex, 5);
        for (char c : Geohash.BASE32.toCharArray()) {
            load.put(hot + c, 100L);
        }
        load.put(Geohash.encode(zoo, 6), 200L);
        load.put(Geohash.encode(new GeoPoint(52.5597, 13.2877), 6), 200L);
        load.put(Geohash.encode(new GeoPoint(52.45, 13.55), 6), 200L);
        Map<String, Object> hotCell = new LinkedHashMap<>();
        hotCell.put("pingsByPartitionBefore", map.loadByPartition(load));
        hotCell.put("split", map.splitHot(load, 0.5));
        CellPartitionMap.Rebalance r = map.rebalance(load, 0.10);
        hotCell.put("moved", r.moved());
        hotCell.put("busiestShareBefore", round(r.busiestShareBefore()));
        hotCell.put("busiestShareAfter", round(r.busiestShareAfter()));
        hotCell.put("pingsByPartitionAfter", map.loadByPartition(load));
        out.put("hotCell", hotCell);
        return out;
    }

    private static Map<String, Object> ping(LocationIngestor in, String driver, GeoPoint at, long seq, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("driver", driver);
        m.put("seq", seq);
        m.put("note", note);
        m.put("result", in.ping(driver, at, seq).name());
        return m;
    }

    private record City(ManualClock clock, LocationIngestor locations, DriverLeases leases, EtaService eta) {
    }

    static City city(GeoPoint... drivers) {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 4), new DriverIndex(6),
                Duration.ofSeconds(15), clock, 1_000);
        for (int i = 0; i < drivers.length; i++) {
            in.ping("d" + (char) ('A' + i), drivers[i], 1);
        }
        in.drainAll();
        return new City(clock, in, new DriverLeases(), etaService(clock));
    }

    static EtaService etaService(ManualClock clock) {
        RoadGraph graph = new RoadGraph(new GeoPoint(52.48, 13.33), new GeoPoint(52.56, 13.47), 500, p -> 30);
        return new EtaService(graph, EtaEstimator.CITY, clock, Duration.ofSeconds(60), Duration.ofMinutes(10), 100,
                3, Duration.ofSeconds(10));
    }

    private static CityDispatcher dispatcher(City c, Mode mode) {
        return new CityDispatcher(c.locations(), c.leases(), c.eta(), c.clock(), CityDispatcher.Config.city(mode));
    }

    private static Map<String, Object> offer(Offer o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trip", o.tripId());
        m.put("driver", o.driverId());
        m.put("etaSeconds", o.etaSeconds());
        return m;
    }

    /** Greedy versus batched on one street, blind writes versus leases, and an offer timeout. */
    static Object dispatch() {
        Map<String, Object> out = new LinkedHashMap<>();
        // Rider 2 at 0 m, driver A at 1,000 m, rider 1 at 1,500 m, driver B at 2,500 m (east).
        GeoPoint rider2 = east(0);
        GeoPoint rider1 = east(1_500);
        City g = city(east(1_000), east(2_500));
        CityDispatcher greedy = dispatcher(g, Mode.GREEDY);
        List<Offer> greedyOffers = new ArrayList<>(greedy.submit(new Request("r1", rider1, T0)));
        greedyOffers.addAll(greedy.submit(new Request("r2", rider2, T0)));
        City b = city(east(1_000), east(2_500));
        CityDispatcher batched = dispatcher(b, Mode.BATCHED);
        batched.submit(new Request("r1", rider1, T0));
        batched.submit(new Request("r2", rider2, T0));
        List<Offer> batchOffers = batched.tick();
        out.put("street", Map.of(
                "greedy", greedyOffers.stream().map(AdvancedGoldenScenarios::offer).toList(),
                "greedyTotalSeconds", greedyOffers.stream().mapToLong(Offer::etaSeconds).sum(),
                "batched", batchOffers.stream().map(AdvancedGoldenScenarios::offer).toList(),
                "batchedTotalSeconds", batchOffers.stream().mapToLong(Offer::etaSeconds).sum()));

        // Two dispatchers saw d1 as free in their (stale) view and offer it to two trips.
        Map<String, Object> race = new LinkedHashMap<>();
        for (boolean conditional : new boolean[] {false, true}) {
            DriverLeases leases = new DriverLeases(conditional);
            var first = leases.tryOffer("d1", "t1", T0, Duration.ofSeconds(10));
            var second = leases.tryOffer("d1", "t2", T0, Duration.ofSeconds(10));
            boolean t1Assigned = first.flatMap(l -> leases.confirm("d1", "t1", l.token(), T0.plusSeconds(3)))
                    .isPresent();
            boolean t2Assigned = second.flatMap(l -> leases.confirm("d1", "t2", l.token(), T0.plusSeconds(4)))
                    .isPresent();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("secondOfferGranted", second.isPresent());
            m.put("t1ToldAssigned", t1Assigned);
            m.put("t2ToldAssigned", t2Assigned);
            m.put("driverTableSays", leases.lease("d1").orElseThrow().tripId());
            m.put("doubleAssignment", t1Assigned && t2Assigned);
            race.put(conditional ? "conditionalLease" : "blindWrite", m);
        }
        out.put("race", race);

        // The nearest driver's phone ignores the offer: it lapses after 10 s and goes to the next.
        City t = city(east(300), east(900));
        CityDispatcher d = dispatcher(t, Mode.GREEDY);
        Offer first = d.submit(new Request("t1", ORIGIN, T0)).get(0);
        t.clock().advance(Duration.ofSeconds(10));
        Offer next = d.tick().get(0);
        Map<String, Object> timeout = new LinkedHashMap<>();
        timeout.put("firstOffer", offer(first));
        timeout.put("reofferAfter10s", offer(next));
        timeout.put("lateAcceptOfFirst", d.accept(first).isPresent());
        timeout.put("acceptOfReoffer", d.accept(next).isPresent());
        out.put("offerTimeout", timeout);
        return out;
    }

    /** ETA sources over time: routed, cached, stale during an outage, fallback, breaker. */
    static Object eta() {
        ManualClock clock = new ManualClock(T0);
        EtaService eta = etaService(clock);
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(etaStep(eta, clock, "first ETA to this pickup", east(2_000), east(0)));
        steps.add(etaStep(eta, clock, "another driver, same pickup", east(-1_200), east(0)));
        eta.routerDown(true);
        clock.advance(Duration.ofSeconds(61));
        steps.add(etaStep(eta, clock, "router down, tree 61 s old", east(2_000), east(0)));
        steps.add(etaStep(eta, clock, "router down, new pickup", east(2_000), east(-3_000)));
        steps.add(etaStep(eta, clock, "third failure opens the breaker", east(2_000), east(-2_500)));
        steps.add(etaStep(eta, clock, "breaker open: router not called", east(2_000), east(-2_000)));
        eta.routerDown(false);
        clock.advance(Duration.ofSeconds(10));
        steps.add(etaStep(eta, clock, "cooldown over, router back", east(2_000), east(-2_000)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("steps", steps);
        out.put("straightLineSecondsFor2km", EtaEstimator.CITY.etaSeconds(2_000));
        out.put("routerCalls", eta.routerCalls());
        out.put("breakerOpens", eta.breakerOpens());
        return out;
    }

    private static Map<String, Object> etaStep(EtaService eta, ManualClock clock, String note, GeoPoint from,
                                               GeoPoint to) {
        EtaService.Eta e = eta.eta(from, to);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("atSecond", Duration.between(T0, clock.instant()).toSeconds());
        m.put("note", note);
        m.put("source", e.source().name());
        m.put("seconds", e.seconds());
        m.put("routerCallsSoFar", eta.routerCalls());
        return m;
    }

    private static List<TripEvent> ride(String trip) {
        return List.of(
                new TripEvent(trip + "-e1", trip, TripStatus.REQUESTED, null, 0),
                new TripEvent(trip + "-e2", trip, TripStatus.MATCHED, "d7", 0),
                new TripEvent(trip + "-e3", trip, TripStatus.ARRIVED, null, 0),
                new TripEvent(trip + "-e4", trip, TripStatus.IN_PROGRESS, null, 0));
    }

    private static TripEvent done(String trip) {
        return new TripEvent(trip + "-e5", trip, TripStatus.COMPLETED, null, 1_840);
    }

    /** Payment hand-off: two naive designs and the outbox, each with a crash in the worst place. */
    static Object tripDurability() {
        Map<String, Object> out = new LinkedHashMap<>();
        {
            TripDatabase db = new TripDatabase();
            PaymentGateway pay = new PaymentGateway(true);
            NaiveTripCompletion naive = new NaiveTripCompletion(db, pay, false);
            ride("t1").forEach(e -> naive.apply(e, Crash.NONE));
            String crash = crashMessage(() -> naive.apply(done("t1"), Crash.AFTER_COMMIT));
            String redelivery = naive.apply(done("t1"), Crash.NONE).name();
            out.put("commitThenCall", outcome(crash, redelivery, db, pay));
        }
        {
            TripDatabase db = new TripDatabase();
            PaymentGateway pay = new PaymentGateway(false);
            NaiveTripCompletion naive = new NaiveTripCompletion(db, pay, true);
            ride("t1").forEach(e -> naive.apply(e, Crash.NONE));
            String crash = crashMessage(() -> naive.apply(done("t1"), Crash.AFTER_CHARGE));
            String redelivery = naive.apply(done("t1"), Crash.NONE).name();
            out.put("callThenCommit", outcome(crash, redelivery, db, pay));
        }
        {
            TripDatabase db = new TripDatabase();
            PaymentGateway pay = new PaymentGateway(true);
            TripEventProcessor p = new TripEventProcessor(db);
            OutboxRelay relay = new OutboxRelay(db, pay);
            ride("t1").forEach(p::apply);
            p.apply(done("t1"));
            String redelivery = p.apply(done("t1")).name();
            relay.crashAfterNextCharge();
            String crash = crashMessage(relay::relayOnce);
            relay.relayOnce();
            Map<String, Object> o = outcome(crash, redelivery, db, pay);
            o.put("outboxRows", db.outbox());
            out.put("transactionalOutbox", o);
        }
        return out;
    }

    private static String crashMessage(Runnable r) {
        try {
            r.run();
            return "no crash";
        } catch (SimulatedCrash e) {
            return e.getMessage();
        }
    }

    private static Map<String, Object> outcome(String crash, String redelivery, TripDatabase db, PaymentGateway pay) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("crash", crash);
        m.put("redeliveredCompletion", redelivery);
        m.put("tripStatus", db.trip("t1").orElseThrow().status().name());
        m.put("providerRequests", pay.requests());
        m.put("timesCharged", pay.chargesFor("t1"));
        return m;
    }

    /** A spike and a noisy tail, raw versus smoothed, sampled every 5 s. */
    static Object surgeSmoothing() {
        long[] raw = {100, 100, 130, 110, 220, 300, 300, 300, 260, 300, 280, 300, 200, 140, 100, 130, 100, 120, 100,
                110};
        SurgeSmoother pass = SurgeSmoother.passThrough(300);
        SurgeSmoother smooth = new SurgeSmoother(0.4, 30, Duration.ofSeconds(30), 300);
        List<Long> rawOut = new ArrayList<>();
        List<Long> smoothOut = new ArrayList<>();
        for (int i = 0; i < raw.length; i++) {
            rawOut.add(pass.update("u336x", raw[i], T0.plusSeconds(5L * i)));
            smoothOut.add(smooth.update("u336x", raw[i], T0.plusSeconds(5L * i)));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("smoother", Map.of("alpha", 0.4, "bandPercentPoints", 30, "minHoldSeconds", 30, "capPercent", 300));
        out.put("raw", rawOut);
        out.put("smoothed", smoothOut);
        out.put("rawChanges", pass.changes("u336x"));
        out.put("smoothedChanges", smooth.changes("u336x"));
        out.put("rawReversals", CitySimulation.reversals(rawOut));
        out.put("smoothedReversals", CitySimulation.reversals(smoothOut));
        return out;
    }

    /** A city fails over from eu-central to eu-west with one write in flight. */
    static Object regionFailover() {
        CityRegionMap regions = new CityRegionMap();
        regions.place("berlin", "eu-central", "eu-west");
        regions.place("munich", "eu-central", "eu-west");
        regions.place("lisbon", "eu-west", "eu-central");
        ReplicatedTripStore store = new ReplicatedTripStore("berlin", regions);
        store.write("eu-central", 1, "t1", "REQUESTED");
        store.write("eu-central", 1, "t1", "MATCHED");
        store.write("eu-central", 1, "t2", "REQUESTED");
        store.write("eu-central", 1, "t1", "ARRIVED");
        store.replicate(2);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("before", regions.placement("berlin"));
        out.put("replicationLagWrites", store.replicationLag());
        out.put("lostOnFailover", store.failover());
        out.put("after", regions.placement("berlin"));
        out.put("eu-westViewAfter", store.trips("eu-west"));
        String fenced;
        try {
            store.write("eu-central", 1, "t1", "IN_PROGRESS");
            fenced = "accepted";
        } catch (ReplicatedTripStore.FencedException e) {
            fenced = e.getMessage();
        }
        out.put("oldHomeWritesAfterwards", fenced);
        store.write("eu-west", 2, "t2", "REQUESTED");
        store.write("eu-west", 2, "t1", "ARRIVED");
        out.put("afterReconciliation", store.trips("eu-west"));
        out.put("citiesInEuWest", regions.citiesIn("eu-west"));
        return out;
    }

    /** The load-test simulation's workload and results (computed once per JVM). */
    static Object loadTest() {
        List<CitySimulation.Run> runs = SimulationRuns.standard();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workload", CitySimulation.Workload.standard());
        out.put("results", runs.stream().map(CitySimulation.Run::result).toList());
        out.put("ingestion", runs.get(2).ingestion());
        out.put("surge", runs.get(2).surge());
        return out;
    }

    static double round(double v) {
        return Math.round(v * 10_000) / 10_000.0;
    }
}
