package com.tutorials.ridesharing.loadtest;

import com.tutorials.ridesharing.dispatch.CityDispatcher;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Mode;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Offer;
import com.tutorials.ridesharing.dispatch.DriverLeases;
import com.tutorials.ridesharing.dispatch.EtaEstimator;
import com.tutorials.ridesharing.dispatch.EtaService;
import com.tutorials.ridesharing.dispatch.RoadGraph;
import com.tutorials.ridesharing.geo.Distance;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.location.CellPartitionMap;
import com.tutorials.ridesharing.location.LocationIngestor;
import com.tutorials.ridesharing.metrics.LatencyHistogram;
import com.tutorials.ridesharing.pricing.SurgePricer;
import com.tutorials.ridesharing.pricing.SurgeSmoother;
import com.tutorials.ridesharing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.TreeMap;

/**
 * A city on a virtual clock: thousands of drivers pinging, riders requesting, and a demand
 * spike at a stadium, driving the real location path, dispatcher, leases, ETA service and
 * surge smoother.
 *
 * <p>Everything runs on one thread in event order (a priority queue of timestamped events)
 * with a seeded random generator, so a run gives the same numbers on every machine. Time is
 * virtual: ten minutes of city take about a second.
 *
 * <p>What is modelled: driver pings every 4 s with 1% duplicated and 1% delayed past the next
 * ping (reordered); index drains every 500 ms; 2% of drivers' phones go silent at 5:00
 * (no more pings, no answers); drivers answer offers (accept, decline or ignore) after a few
 * seconds; a driver drives to the pickup at the offered ETA, then to the drop-off, then is
 * free again where it dropped the rider; riders give up after 2 minutes without a driver;
 * the routing service is down from 7:00 to 7:30. What is not: traffic that changes over time,
 * drivers repositioning towards surge, cancellations by riders after a match.
 *
 * @author Animesh Kumar Dubey
 */
public final class CitySimulation {

    /**
     * The modelled city.
     *
     * @param seed               random seed
     * @param drivers            drivers online at the start
     * @param durationSec        simulated seconds
     * @param pingIntervalMs     time between two pings of one driver
     * @param driverSigmaM       spread of drivers around the centre (normal, metres)
     * @param baseRatePerSec     ride requests per second across the city until the spike ends (rush hour)
     * @param lateRatePerSec     ride requests per second across the city after that
     * @param baseSigmaM         spread of ordinary pickups around the centre
     * @param spikeEastM         stadium position east of the centre
     * @param spikeNorthM        stadium position north of the centre
     * @param spikeSigmaM        spread of pickups around the stadium
     * @param spikeRatePerSec    extra requests per second at the stadium during the spike
     * @param spikeStartSec      spike start
     * @param spikeEndSec        spike end
     * @param tripMeanM          mean straight-line trip length (exponential)
     * @param silentShare        share of drivers whose phone dies at {@code silentAtSec}
     * @param silentAtSec        when
     * @param routerDownFromSec  routing outage start
     * @param routerDownToSec    routing outage end
     * @param partitions         location ingestion partitions
     * @param splitAtSec         when hot cells are split and partitions rebalanced
     * @param stallFromSec       the stadium partition's drain worker stalls (a long GC pause) from here
     * @param stallToSec         to here (shorter than the 15 s TTL)
     */
    public record Workload(long seed, int drivers, int durationSec, int pingIntervalMs, double driverSigmaM,
                           double baseRatePerSec, double lateRatePerSec, double baseSigmaM, double spikeEastM, double spikeNorthM,
                           double spikeSigmaM, double spikeRatePerSec, int spikeStartSec, int spikeEndSec,
                           double tripMeanM, double silentShare, int silentAtSec, int routerDownFromSec,
                           int routerDownToSec, int partitions, int splitAtSec, int stallFromSec, int stallToSec) {

        /** @return the city used by {@code make load-test} and the golden file */
        public static Workload standard() {
            return new Workload(20261217L, 3_000, 720, 4_000, 4_000, 9.0, 2.0, 3_000, -4_000, -3_000, 500, 2.0,
                    180, 360, 2_500, 0.02, 300, 420, 450, 8, 120, 650, 660);
        }
    }

    /**
     * One matching configuration.
     *
     * @param name        label in the table
     * @param mode        greedy or batched
     * @param conditional conditional lease writes (false: blind overwrite, unsafe)
     * @param batchWindow batch length in batched mode
     */
    public record Config(String name, Mode mode, boolean conditional, Duration batchWindow) {
    }

    /**
     * Matching results of one configuration.
     *
     * @param config            label
     * @param requests          ride requests
     * @param matched           requests whose driver accepted
     * @param abandoned         riders who gave up after 2 minutes
     * @param matchRate         matched / requests (requests still open at the end count as unmatched)
     * @param pickupMeanSec     pickup ETA of matched trips, mean (what batching minimises)
     * @param pickupP50Sec      median
     * @param pickupP95Sec      95th percentile
     * @param pickupP99Sec      99th percentile
     * @param spikePickupP95Sec 95th percentile for pickups at the stadium during the spike
     * @param waitP50Sec        request to accepted offer, median
     * @param waitP95Sec        95th percentile
     * @param waitP99Sec        99th percentile
     * @param offers            offers sent
     * @param reoffers          offers that lapsed or were declined and went to the next driver
     * @param leaseConflicts    offers refused because another trip held the driver
     * @param lateAccepts       accepts refused (offer lapsed or was given away)
     * @param doubleAssignments times a driver on a trip was assigned to a second one (must be 0)
     * @param etaFallbacks      ETAs from the straight-line fallback
     * @param etaStale          ETAs from an expired cached tree during the outage
     * @param breakerOpens      times the routing breaker opened
     */
    public record Result(String config, int requests, int matched, int abandoned, double matchRate,
                         double pickupMeanSec, double pickupP50Sec, double pickupP95Sec, double pickupP99Sec, double spikePickupP95Sec,
                         double waitP50Sec, double waitP95Sec, double waitP99Sec, long offers, long reoffers,
                         long leaseConflicts, long lateAccepts, int doubleAssignments, long etaFallbacks,
                         long etaStale, long breakerOpens) {
    }

    /**
     * The location path's numbers (the same pings in every configuration).
     *
     * @param pingsReceived          pings received
     * @param pingsPerSec            received per second
     * @param coalesced              pings that replaced a pending one
     * @param stale                  duplicates and reordered pings dropped
     * @param shed                   pings dropped by a full mailbox
     * @param expiredDrivers         drivers removed by the TTL (silent phones)
     * @param offersToSilentPhones   offers sent to a phone that had gone silent (before its TTL ran out)
     * @param applyLagP50Ms          ping received to index updated, median
     * @param applyLagP99Ms          99th percentile (over the last 65,536 pings, which include the stall)
     * @param applyLagMaxMs          worst (the stalled partition)
     * @param busiestShareHashOnly   busiest partition's share of pings with hash placement
     * @param busiestShareAfterSplit after splitting hot cells and rebalancing
     * @param splitCells             base cells split
     * @param movedCells             routing cells moved by the rebalance
     */
    public record Ingestion(long pingsReceived, double pingsPerSec, long coalesced, long stale, long shed,
                            long expiredDrivers, long offersToSilentPhones, double applyLagP50Ms,
                            double applyLagP99Ms, double applyLagMaxMs,
                            double busiestShareHashOnly, double busiestShareAfterSplit, List<String> splitCells,
                            int movedCells) {
    }

    /**
     * Surge in the stadium's zone, sampled every 5 s.
     *
     * @param cell            the surge zone (geohash precision 5)
     * @param seconds         sample times
     * @param demand          requests in the last 20 s
     * @param supply          free drivers in the zone
     * @param raw             multiplier without smoothing (percent)
     * @param smoothed        published multiplier with smoothing (percent)
     * @param rawChanges      published changes without smoothing
     * @param smoothedChanges with smoothing
     * @param rawReversals    times the price turned (went up after going down, or down after up), raw
     * @param smoothedReversals with smoothing
     */
    public record Surge(String cell, List<Integer> seconds, List<Long> demand, List<Long> supply, List<Long> raw,
                        List<Long> smoothed, int rawChanges, int smoothedChanges, int rawReversals,
                        int smoothedReversals) {
    }

    /**
     * Everything one run measured.
     *
     * @param result    matching numbers
     * @param ingestion location path numbers
     * @param surge     surge series
     */
    public record Run(Result result, Ingestion ingestion, Surge surge) {
    }

    static final Instant START = Instant.parse("2026-12-17T18:00:00Z");
    static final GeoPoint CENTER = new GeoPoint(52.52, 13.405);
    private static final double HALF_SIDE_M = 15_000;
    private static final Duration TTL = Duration.ofSeconds(15);
    private static final Duration MAX_WAIT = Duration.ofSeconds(120);
    private static final EtaEstimator TRIP_SPEED = new EtaEstimator(140, 25_000);

    /** @return the four configurations of the table */
    public static List<Config> standardConfigs() {
        return List.of(
                new Config("greedy, blind writes (unsafe)", Mode.GREEDY, false, Duration.ofSeconds(2)),
                new Config("greedy, conditional lease", Mode.GREEDY, true, Duration.ofSeconds(2)),
                new Config("batched 2 s, conditional lease", Mode.BATCHED, true, Duration.ofSeconds(2)),
                new Config("batched 5 s, conditional lease", Mode.BATCHED, true, Duration.ofSeconds(5)));
    }

    /** @return every configuration on the standard workload */
    public static List<Run> runAll() {
        List<Run> out = new ArrayList<>();
        for (Config c : standardConfigs()) {
            out.add(run(Workload.standard(), c));
        }
        return out;
    }

    // ------------------------------------------------------------------ model

    private enum Kind { PING, DELAYED_PING, DRAIN, EXPIRE, TICK, REQUEST, ANSWER, TRIP_END, SURGE, SPLIT, ROUTER }

    private record Event(long atMs, long seq, Kind kind, Object payload) {
    }

    private enum Answer { ACCEPT, DECLINE, IGNORE }

    private record OfferAnswer(Offer offer, Answer answer) {
    }

    private record DelayedPing(String driverId, GeoPoint at, long seq) {
    }

    private record Ride(String tripId, GeoPoint pickup, GeoPoint dropoff, long requestedMs, boolean spike) {
    }

    private static final class Driver {
        final String id;
        GeoPoint pos;
        long seq;
        boolean silent;
        // Current trip: drive from 'from' to pickup until pickupMs, then to dropoff until endMs.
        GeoPoint from;
        GeoPoint pickup;
        GeoPoint dropoff;
        long startMs;
        long pickupMs;
        long endMs;
        String tripId;
        long token;

        Driver(String id, GeoPoint pos) {
            this.id = id;
            this.pos = pos;
        }

        boolean busy() {
            return tripId != null;
        }

        GeoPoint positionAt(long nowMs) {
            if (!busy()) {
                return pos;
            }
            if (nowMs < pickupMs) {
                return lerp(from, pickup, (double) (nowMs - startMs) / Math.max(1, pickupMs - startMs));
            }
            return lerp(pickup, dropoff, (double) (nowMs - pickupMs) / Math.max(1, endMs - pickupMs));
        }
    }

    private final Workload w;
    private final Config config;
    private final Random rnd;
    private final ManualClock clock = new ManualClock(START);
    private final PriorityQueue<Event> queue = new PriorityQueue<>((a, b) -> a.atMs() != b.atMs()
            ? Long.compare(a.atMs(), b.atMs()) : Long.compare(a.seq(), b.seq()));
    private long eventSeq;
    private long rideIds;
    private long nowMs;
    private final Map<String, Driver> drivers = new TreeMap<>();
    private final Map<String, Ride> rides = new TreeMap<>();
    private final LocationIngestor ingestor;
    private final DriverLeases leases;
    private final EtaService eta;
    private final CityDispatcher dispatcher;
    private final LatencyHistogram pickup = new LatencyHistogram(1 << 16);
    private final LatencyHistogram spikePickup = new LatencyHistogram(1 << 16);
    private final LatencyHistogram wait = new LatencyHistogram(1 << 16);
    private int requests;
    private int matched;
    private int abandoned;
    private int doubleAssignments;
    private long offersToSilentPhones;
    // Location load measurement.
    private double busiestBefore;
    private double busiestAfter;
    private List<String> splitCells = List.of();
    private int movedCells;
    // Surge.
    private final String surgeCell;
    private int stalledPartition;
    private final Deque<Long> surgeRequests = new ArrayDeque<>();
    private final SurgeSmoother rawSurge = SurgeSmoother.passThrough(SurgePricer.DEFAULT_CAP_PERCENT);
    private final SurgeSmoother smoothSurge = new SurgeSmoother(0.4, 30, Duration.ofSeconds(30),
            SurgePricer.DEFAULT_CAP_PERCENT);
    private final List<Integer> surgeSeconds = new ArrayList<>();
    private final List<Long> surgeDemand = new ArrayList<>();
    private final List<Long> surgeSupply = new ArrayList<>();
    private final List<Long> surgeRaw = new ArrayList<>();
    private final List<Long> surgeSmoothed = new ArrayList<>();

    private CitySimulation(Workload w, Config config) {
        this.w = w;
        this.config = config;
        this.rnd = new Random(w.seed());
        DriverIndex index = new DriverIndex(6);
        this.ingestor = new LocationIngestor(new CellPartitionMap(5, w.partitions()), index, TTL, clock, 10_000);
        this.leases = new DriverLeases(config.conditional());
        GeoPoint stadium = offset(CENTER, w.spikeEastM(), w.spikeNorthM());
        RoadGraph graph = new RoadGraph(offset(CENTER, -HALF_SIDE_M, -HALF_SIDE_M),
                offset(CENTER, HALF_SIDE_M, HALF_SIDE_M), 500, p -> {
                    if (Distance.metres(p, stadium) < 1_500) {
                        return 14; // event traffic around the stadium
                    }
                    return Distance.metres(p, CENTER) < 3_000 ? 20 : 32;
                });
        this.eta = new EtaService(graph, EtaEstimator.CITY, clock, Duration.ofSeconds(60), Duration.ofMinutes(10),
                2_000, 3, Duration.ofSeconds(10));
        CityDispatcher.Config city = CityDispatcher.Config.city(config.mode());
        this.dispatcher = new CityDispatcher(ingestor, leases, eta, clock, new CityDispatcher.Config(city.mode(),
                city.candidates(), city.maxPickupMetres(), city.offerTimeout(), config.batchWindow(),
                city.viewRefresh()));
        this.surgeCell = Geohash.encode(stadium, 5);
        this.stalledPartition = ingestor.map().partitionOf(Geohash.encode(stadium, LocationIngestor.LOAD_PRECISION));
    }

    /**
     * Runs one configuration.
     *
     * @param w      the workload
     * @param config the configuration
     * @return the measurements
     */
    public static Run run(Workload w, Config config) {
        return new CitySimulation(w, config).simulate();
    }

    private Run simulate() {
        long endMs = w.durationSec() * 1_000L;
        for (int i = 0; i < w.drivers(); i++) {
            String id = String.format("d%04d", i + 1);
            Driver d = new Driver(id, randomPoint(CENTER, w.driverSigmaM()));
            drivers.put(id, d);
            schedule(rnd.nextInt(w.pingIntervalMs()), Kind.PING, id);
        }
        scheduleArrivals(0, w.spikeEndSec() * 1_000L, w.baseRatePerSec(), false);
        scheduleArrivals(w.spikeEndSec() * 1_000L, endMs, w.lateRatePerSec(), false);
        scheduleArrivals(w.spikeStartSec() * 1_000L, w.spikeEndSec() * 1_000L, w.spikeRatePerSec(), true);
        for (long t = 500; t < endMs; t += 500) {
            schedule(t, Kind.DRAIN, null);
        }
        for (long t = 1_000; t < endMs; t += 1_000) {
            schedule(t, Kind.TICK, null);
        }
        for (long t = 5_000; t < endMs; t += 5_000) {
            schedule(t, Kind.EXPIRE, null);
        }
        for (long t = 5_000; t <= endMs; t += 5_000) {
            schedule(t, Kind.SURGE, null);
        }
        schedule(w.splitAtSec() * 1_000L - 1, Kind.SPLIT, null);
        schedule(w.routerDownFromSec() * 1_000L, Kind.ROUTER, Boolean.TRUE);
        schedule(w.routerDownToSec() * 1_000L, Kind.ROUTER, Boolean.FALSE);
        List<String> ids = new ArrayList<>(drivers.keySet());
        int silent = (int) Math.round(w.drivers() * w.silentShare());
        for (int i = 0; i < silent; i++) {
            String id = ids.get(rnd.nextInt(ids.size()));
            schedule(w.silentAtSec() * 1_000L, Kind.PING, "silence:" + id);
        }
        while (!queue.isEmpty() && queue.peek().atMs() <= endMs) {
            Event e = queue.poll();
            advanceTo(e.atMs());
            handle(e);
        }
        return new Run(result(), ingestion(), surge());
    }

    private void handle(Event e) {
        switch (e.kind()) {
            case PING -> onPing((String) e.payload());
            case DELAYED_PING -> {
                DelayedPing p = (DelayedPing) e.payload();
                ingestor.ping(p.driverId(), p.at(), p.seq());
            }
            case DRAIN -> {
                boolean stalled = nowMs >= w.stallFromSec() * 1_000L && nowMs < w.stallToSec() * 1_000L;
                for (int p = 0; p < w.partitions(); p++) {
                    if (!(stalled && p == stalledPartition)) {
                        ingestor.drain(p);
                    }
                }
            }
            case EXPIRE -> ingestor.expire();
            case TICK -> {
                for (CityDispatcher.Request r : dispatcher.abandon(MAX_WAIT)) {
                    abandoned++;
                    rides.remove(r.tripId());
                }
                sendOffers(dispatcher.tick());
            }
            case REQUEST -> onRequest((Ride) e.payload());
            case ANSWER -> onAnswer((OfferAnswer) e.payload());
            case TRIP_END -> onTripEnd((String) e.payload());
            case SURGE -> onSurgeSample();
            case SPLIT -> onSplit(e.payload() != null);
            case ROUTER -> eta.routerDown((Boolean) e.payload());
        }
    }

    private void onPing(String payload) {
        if (payload.startsWith("silence:")) {
            drivers.get(payload.substring(8)).silent = true;
            return;
        }
        Driver d = drivers.get(payload);
        if (d.silent) {
            return; // the phone died: no more pings, and it stops being rescheduled
        }
        if (!d.busy()) {
            d.pos = clamp(offset(d.pos, rnd.nextGaussian() * 40, rnd.nextGaussian() * 40));
        }
        GeoPoint at = d.positionAt(nowMs);
        d.seq++;
        ingestor.ping(d.id, at, d.seq);
        double fault = rnd.nextDouble();
        if (fault < 0.01) {
            ingestor.ping(d.id, at, d.seq); // a retry: same sequence number
        } else if (fault < 0.02) {
            // Delivered after the next ping: it must not move the car back.
            schedule(nowMs + w.pingIntervalMs() + 1_500, Kind.DELAYED_PING, new DelayedPing(d.id, at, d.seq));
        }
        schedule(nowMs + w.pingIntervalMs(), Kind.PING, d.id);
    }

    private void onRequest(Ride ride) {
        requests++;
        rides.put(ride.tripId(), ride);
        if (Geohash.encode(ride.pickup(), 5).equals(surgeCell)) {
            surgeRequests.addLast(nowMs);
        }
        sendOffers(dispatcher.submit(new CityDispatcher.Request(ride.tripId(), ride.pickup(), clock.instant())));
    }

    private void sendOffers(List<Offer> offers) {
        for (Offer o : offers) {
            Driver d = drivers.get(o.driverId());
            if (d.silent) {
                offersToSilentPhones++;
                continue; // nobody will answer: the lease lapses after the accept timeout
            }
            double r = rnd.nextDouble();
            Answer a = r < 0.80 ? Answer.ACCEPT : r < 0.88 ? Answer.DECLINE : Answer.IGNORE;
            long delay = a == Answer.DECLINE ? 1_000 + rnd.nextInt(3_000) : 2_000 + rnd.nextInt(6_000);
            if (a != Answer.IGNORE) {
                schedule(nowMs + delay, Kind.ANSWER, new OfferAnswer(o, a));
            }
        }
    }

    private void onAnswer(OfferAnswer oa) {
        Offer o = oa.offer();
        if (oa.answer() == Answer.DECLINE) {
            sendOffers(dispatcher.decline(o));
            return;
        }
        Optional<DriverLeases.Lease> lease = dispatcher.accept(o);
        if (lease.isEmpty()) {
            return; // lapsed or given away; the trip was already re-offered
        }
        Ride ride = rides.get(o.tripId());
        if (ride == null) {
            return;
        }
        Driver d = drivers.get(o.driverId());
        matched++;
        pickup.record(o.etaSeconds() * 1_000_000);
        if (ride.spike()) {
            spikePickup.record(o.etaSeconds() * 1_000_000);
        }
        wait.record((nowMs - ride.requestedMs()) * 1_000);
        if (d.busy()) {
            doubleAssignments++; // the system told two riders the same car is coming
            return;
        }
        d.from = d.positionAt(nowMs);
        d.pickup = ride.pickup();
        d.dropoff = ride.dropoff();
        d.startMs = nowMs;
        d.pickupMs = nowMs + o.etaSeconds() * 1_000;
        d.endMs = d.pickupMs + TRIP_SPEED.etaSeconds(Distance.metres(ride.pickup(), ride.dropoff())) * 1_000;
        d.tripId = ride.tripId();
        d.token = lease.get().token();
        schedule(d.endMs, Kind.TRIP_END, d.id);
    }

    private void onTripEnd(String driverId) {
        Driver d = drivers.get(driverId);
        d.pos = d.dropoff;
        dispatcher.tripEnded(d.id, d.token);
        rides.remove(d.tripId);
        d.tripId = null;
    }

    private void onSplit(boolean measureOnly) {
        Map<String, Long> load = ingestor.pingsByCell();
        if (measureOnly) {
            busiestAfter = share(ingestor.map().loadByPartition(load));
            return;
        }
        // The first two minutes of pings, placed by hash: how uneven is it?
        busiestBefore = share(ingestor.map().loadByPartition(load));
        splitCells = ingestor.map().splitHot(load, 0.08);
        movedCells = ingestor.map().rebalance(load, 0.10).moved().size();
        ingestor.resetLoad();
        schedule(nowMs + w.splitAtSec() * 1_000L, Kind.SPLIT, Boolean.TRUE);
    }

    private void onSurgeSample() {
        while (!surgeRequests.isEmpty() && surgeRequests.peekFirst() <= nowMs - 20_000) {
            surgeRequests.removeFirst();
        }
        long demand = surgeRequests.size();
        Instant now = clock.instant();
        long supply = ingestor.index().driversIn(surgeCell).stream()
                .filter(id -> leases.isFree(id, now) && ingestor.isFresh(id)).count();
        long raw = SurgePricer.multiplierPercent(demand, supply, SurgePricer.DEFAULT_CAP_PERCENT);
        surgeSeconds.add((int) (nowMs / 1_000));
        surgeDemand.add(demand);
        surgeSupply.add(supply);
        surgeRaw.add(rawSurge.update(surgeCell, raw, now));
        surgeSmoothed.add(smoothSurge.update(surgeCell, raw, now));
    }

    // ------------------------------------------------------------------ results

    private Result result() {
        return new Result(config.name(), requests, matched, abandoned, round((double) matched / requests, 4),
                round(pickup.count() == 0 ? 0 : pickup.sumMicros() / 1e6 / pickup.count(), 1), sec(pickup, 0.50), sec(pickup, 0.95), sec(pickup, 0.99), sec(spikePickup, 0.95),
                round(wait.percentileMicros(0.50) / 1e6, 1), round(wait.percentileMicros(0.95) / 1e6, 1),
                round(wait.percentileMicros(0.99) / 1e6, 1), dispatcher.offersMade(),
                dispatcher.offersLapsed() + dispatcher.declines(), leases.conflicts(), leases.lateAccepts(),
                doubleAssignments, eta.count(EtaService.Source.FALLBACK), eta.count(EtaService.Source.STALE_CACHE),
                eta.breakerOpens());
    }

    private Ingestion ingestion() {
        return new Ingestion(ingestor.received(), round(ingestor.received() / (double) w.durationSec(), 1),
                ingestor.coalesced(), ingestor.stale(), ingestor.shed(), ingestor.expired(), offersToSilentPhones,
                round(ingestor.applyLag().percentileMicros(0.50) / 1_000.0, 1),
                round(ingestor.applyLag().percentileMicros(0.99) / 1_000.0, 1),
                round(ingestor.applyLag().percentileMicros(1.0) / 1_000.0, 1), round(busiestBefore, 4),
                round(busiestAfter, 4), splitCells, movedCells);
    }

    private Surge surge() {
        return new Surge(surgeCell, surgeSeconds, surgeDemand, surgeSupply, surgeRaw, surgeSmoothed,
                rawSurge.changes(surgeCell), smoothSurge.changes(surgeCell), reversals(surgeRaw),
                reversals(surgeSmoothed));
    }

    /**
     * Flapping: how often the direction of change flips.
     *
     * @param values a series
     * @return direction changes (up after down, or down after up)
     */
    public static int reversals(List<Long> values) {
        int turns = 0;
        long lastDirection = 0;
        for (int i = 1; i < values.size(); i++) {
            long d = Long.signum(values.get(i) - values.get(i - 1));
            if (d != 0) {
                if (lastDirection != 0 && d != lastDirection) {
                    turns++;
                }
                lastDirection = d;
            }
        }
        return turns;
    }

    private static double sec(LatencyHistogram h, double q) {
        return h.percentileMicros(q) / 1_000_000.0;
    }

    private static double share(long[] load) {
        long total = 0;
        long max = 0;
        for (long l : load) {
            total += l;
            max = Math.max(max, l);
        }
        return total == 0 ? 0 : (double) max / total;
    }

    static double round(double v, int digits) {
        double f = StrictMath.pow(10, digits);
        return Math.round(v * f) / f;
    }

    // ------------------------------------------------------------------ helpers

    private void scheduleArrivals(long fromMs, long toMs, double ratePerSec, boolean spike) {
        GeoPoint stadium = offset(CENTER, w.spikeEastM(), w.spikeNorthM());
        double t = fromMs;
        while (true) {
            t += -StrictMath.log(1 - rnd.nextDouble()) * 1_000 / ratePerSec;
            if (t >= toMs) {
                return;
            }
            GeoPoint pickupAt = spike ? randomPoint(stadium, w.spikeSigmaM()) : randomPoint(CENTER, w.baseSigmaM());
            double angle = rnd.nextDouble() * 2 * Math.PI;
            double dist = -StrictMath.log(1 - rnd.nextDouble()) * w.tripMeanM();
            GeoPoint dropoffAt = clamp(offset(pickupAt, StrictMath.cos(angle) * dist, StrictMath.sin(angle) * dist));
            String id = String.format("t%06d", ++rideIds);
            schedule((long) t, Kind.REQUEST, new Ride(id, pickupAt, dropoffAt, (long) t, spike));
        }
    }

    private void schedule(long atMs, Kind kind, Object payload) {
        queue.add(new Event(atMs, ++eventSeq, kind, payload));
    }

    private void advanceTo(long atMs) {
        if (atMs > nowMs) {
            clock.advance(Duration.ofMillis(atMs - nowMs));
            nowMs = atMs;
        }
    }

    private GeoPoint randomPoint(GeoPoint around, double sigmaM) {
        return clamp(offset(around, rnd.nextGaussian() * sigmaM, rnd.nextGaussian() * sigmaM));
    }

    private static GeoPoint clamp(GeoPoint p) {
        double maxLat = HALF_SIDE_M * 0.98 / Distance.METRES_PER_DEGREE;
        double maxLon = maxLat / StrictMath.cos(StrictMath.toRadians(CENTER.lat()));
        return new GeoPoint(Math.max(CENTER.lat() - maxLat, Math.min(CENTER.lat() + maxLat, p.lat())),
                Math.max(CENTER.lon() - maxLon, Math.min(CENTER.lon() + maxLon, p.lon())));
    }

    static GeoPoint offset(GeoPoint p, double eastM, double northM) {
        double lat = p.lat() + northM / Distance.METRES_PER_DEGREE;
        double lon = p.lon() + eastM / (Distance.METRES_PER_DEGREE * StrictMath.cos(StrictMath.toRadians(p.lat())));
        return new GeoPoint(lat, lon);
    }

    private static GeoPoint lerp(GeoPoint a, GeoPoint b, double f) {
        double t = Math.max(0, Math.min(1, f));
        return new GeoPoint(a.lat() + (b.lat() - a.lat()) * t, a.lon() + (b.lon() - a.lon()) * t);
    }
}
