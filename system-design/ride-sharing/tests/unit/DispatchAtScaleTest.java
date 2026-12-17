package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.dispatch.CityDispatcher;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Mode;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Offer;
import com.tutorials.ridesharing.dispatch.CityDispatcher.Request;
import com.tutorials.ridesharing.dispatch.DriverLeases;
import com.tutorials.ridesharing.dispatch.EtaEstimator;
import com.tutorials.ridesharing.dispatch.EtaService;
import com.tutorials.ridesharing.dispatch.EtaService.Source;
import com.tutorials.ridesharing.dispatch.Hungarian;
import com.tutorials.ridesharing.dispatch.RoadGraph;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.location.CellPartitionMap;
import com.tutorials.ridesharing.location.LocationIngestor;
import com.tutorials.ridesharing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Dispatch at city scale: exactly-once driver assignment with leases, the optimal batch
 * assignment, offer timeouts and re-offers, and the cached road-graph ETA with its fallback.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DispatchAtScaleTest {

    private static final Instant T0 = Instant.parse("2026-12-17T18:00:00Z");
    private static final Duration OFFER = Duration.ofSeconds(10);
    private static final GeoPoint ORIGIN = new GeoPoint(52.52, 13.40);

    /** A point {@code east} metres east of {@link #ORIGIN}. */
    private static GeoPoint east(double metres) {
        return new GeoPoint(ORIGIN.lat(), ORIGIN.lon() + metres / (111_195 * Math.cos(Math.toRadians(ORIGIN.lat()))));
    }

    // ------------------------------------------------------------ leases

    @Test
    void conditionalLeaseRefusesASecondTripForAnOfferedDriver() {
        DriverLeases leases = new DriverLeases();
        DriverLeases.Lease first = leases.tryOffer("d1", "t1", T0, OFFER).orElseThrow();
        assertTrue(leases.tryOffer("d1", "t2", T0.plusSeconds(1), OFFER).isEmpty());
        assertEquals(1, leases.conflicts());
        assertEquals(DriverLeases.State.ASSIGNED,
                leases.confirm("d1", "t1", first.token(), T0.plusSeconds(3)).orElseThrow().state());
        assertTrue(leases.tryOffer("d1", "t3", T0.plusSeconds(60), OFFER).isEmpty(), "an assignment never lapses");
    }

    @Test
    void blindWritesLetTwoTripsBelieveTheyHaveTheSameDriver() {
        // The anomaly the conditional write prevents: two dispatchers read "d1 is free"
        // from a stale view, both write an offer, both accepts are applied.
        DriverLeases blind = new DriverLeases(false);
        DriverLeases.Lease a = blind.tryOffer("d1", "t1", T0, OFFER).orElseThrow();
        DriverLeases.Lease b = blind.tryOffer("d1", "t2", T0, OFFER).orElseThrow();
        assertTrue(blind.confirm("d1", "t1", a.token(), T0.plusSeconds(2)).isPresent());
        assertTrue(blind.confirm("d1", "t2", b.token(), T0.plusSeconds(3)).isPresent());
        // Trip t1's rider was told "your driver is coming"; the table now says t2.
        assertEquals("t2", blind.lease("d1").orElseThrow().tripId());

        DriverLeases safe = new DriverLeases(true);
        DriverLeases.Lease s = safe.tryOffer("d1", "t1", T0, OFFER).orElseThrow();
        assertTrue(safe.tryOffer("d1", "t2", T0, OFFER).isEmpty());
        assertTrue(safe.confirm("d1", "t2", s.token(), T0.plusSeconds(3)).isEmpty(), "wrong trip");
        assertTrue(safe.confirm("d1", "t1", s.token(), T0.plusSeconds(3)).isPresent());
    }

    @Test
    void aLateAcceptAfterTheOfferLapsedIsRefusedAndAStaleTokenCannotRelease() {
        DriverLeases leases = new DriverLeases();
        DriverLeases.Lease old = leases.tryOffer("d1", "t1", T0, OFFER).orElseThrow();
        DriverLeases.Lease fresh = leases.tryOffer("d1", "t2", T0.plusSeconds(11), OFFER).orElseThrow();
        assertTrue(leases.confirm("d1", "t1", old.token(), T0.plusSeconds(12)).isEmpty());
        assertEquals(1, leases.lateAccepts());
        assertFalse(leases.release("d1", old.token()), "the fencing token is stale");
        assertTrue(leases.release("d1", fresh.token()));
        assertTrue(leases.isFree("d1", T0.plusSeconds(12)));
    }

    @Test
    void underConcurrentRequestsExactlyOneTripGetsTheDriver() throws Exception {
        DriverLeases leases = new DriverLeases();
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String trip = "t" + i;
            results.add(pool.submit(() -> {
                go.await();
                return leases.tryOffer("d1", trip, T0, OFFER)
                        .flatMap(l -> leases.confirm("d1", trip, l.token(), T0.plusSeconds(1)))
                        .isPresent();
            }));
        }
        go.countDown();
        int won = 0;
        for (Future<Boolean> f : results) {
            won += f.get() ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(1, won);
        assertEquals(threads - 1, leases.conflicts());
    }

    // ------------------------------------------------------------ Hungarian

    @Test
    void hungarianFindsTheMinimumTotalWhereGreedyDoesNot() {
        // Rows are riders, columns drivers, cells pickup seconds. Greedy in arrival order
        // gives rider 0 its nearest driver (60 s) and leaves rider 1 with 600 s.
        long[][] cost = {{60, 70}, {80, 600}};
        int[] best = Hungarian.solve(cost);
        assertEquals(1, best[0]);
        assertEquals(0, best[1]);
        assertEquals(150, cost[0][best[0]] + cost[1][best[1]], "greedy would total 660");
    }

    @Test
    void hungarianMatchesBruteForceOnRandomRectangularMatrices() {
        Random random = new Random(7);
        for (int round = 0; round < 200; round++) {
            int n = 1 + random.nextInt(4);
            int m = n + random.nextInt(3);
            long[][] cost = new long[n][m];
            for (long[] row : cost) {
                for (int j = 0; j < m; j++) {
                    row[j] = random.nextInt(1_000);
                }
            }
            int[] a = Hungarian.solve(cost);
            long total = 0;
            boolean[] used = new boolean[m];
            for (int i = 0; i < n; i++) {
                assertFalse(used[a[i]], "a column is used once");
                used[a[i]] = true;
                total += cost[i][a[i]];
            }
            assertEquals(bruteForce(cost, 0, new boolean[m]), total, "round " + round);
        }
    }

    private static long bruteForce(long[][] cost, int row, boolean[] used) {
        if (row == cost.length) {
            return 0;
        }
        long best = Long.MAX_VALUE;
        for (int j = 0; j < cost[row].length; j++) {
            if (!used[j]) {
                used[j] = true;
                best = Math.min(best, cost[row][j] + bruteForce(cost, row + 1, used));
                used[j] = false;
            }
        }
        return best;
    }

    // ------------------------------------------------------------ the dispatcher

    private record City(ManualClock clock, LocationIngestor locations, DriverLeases leases, EtaService eta) {
    }

    private static City city(GeoPoint... drivers) {
        ManualClock clock = new ManualClock(T0);
        LocationIngestor in = new LocationIngestor(new CellPartitionMap(5, 4), new DriverIndex(6),
                Duration.ofSeconds(15), clock, 1_000);
        for (int i = 0; i < drivers.length; i++) {
            in.ping("d" + (char) ('A' + i), drivers[i], 1);
        }
        in.drainAll();
        RoadGraph graph = new RoadGraph(new GeoPoint(52.48, 13.33), new GeoPoint(52.56, 13.47), 500, p -> 30);
        EtaService eta = new EtaService(graph, EtaEstimator.CITY, clock, Duration.ofSeconds(60),
                Duration.ofMinutes(10), 100, 3, Duration.ofSeconds(10));
        return new City(clock, in, new DriverLeases(), eta);
    }

    private static CityDispatcher dispatcher(City c, Mode mode) {
        return new CityDispatcher(c.locations(), c.leases(), c.eta(), c.clock(), CityDispatcher.Config.city(mode));
    }

    @Test
    void anUnansweredOfferLapsesAndGoesToTheNextDriver() {
        City c = city(east(300), east(900));
        CityDispatcher d = dispatcher(c, Mode.GREEDY);
        Offer first = d.submit(new Request("t1", ORIGIN, T0)).get(0);
        assertEquals("dA", first.driverId());
        c.clock().advance(Duration.ofSeconds(9));
        assertTrue(d.tick().isEmpty(), "still within the 10 s to answer");
        c.clock().advance(Duration.ofSeconds(1));
        List<Offer> again = d.tick();
        assertEquals(1, again.size());
        assertEquals("dB", again.get(0).driverId(), "the silent driver is skipped for this trip");
        assertEquals(1, d.offersLapsed());
        assertTrue(d.accept(first).isEmpty(), "dA answers too late");
        assertTrue(d.accept(again.get(0)).isPresent());
        assertEquals(0, d.outstandingCount());
    }

    @Test
    void aDeclineIsReofferedAtOnce() {
        City c = city(east(300), east(900));
        CityDispatcher d = dispatcher(c, Mode.GREEDY);
        Offer first = d.submit(new Request("t1", ORIGIN, T0)).get(0);
        List<Offer> next = d.decline(first);
        assertEquals("dB", next.get(0).driverId());
        assertEquals(1, d.declines());
        assertTrue(c.leases().isFree("dA", c.clock().instant()), "the decliner is free for other trips");
    }

    @Test
    void batchedMatchingLowersTotalPickupTimeWhereGreedyIsShortSighted() {
        // On one street: rider 2 at 0 m, driver A at 1,000 m, rider 1 at 1,500 m, driver B at 2,500 m.
        // Greedy: rider 1 takes A (500 m), rider 2 gets B (2,500 m), 3,000 m in all.
        // Best: rider 1 takes B (1,000 m), rider 2 takes A (1,000 m), 2,000 m in all.
        GeoPoint rider2 = east(0);
        GeoPoint rider1 = east(1_500);
        City g = city(east(1_000), east(2_500));
        CityDispatcher greedy = dispatcher(g, Mode.GREEDY);
        Offer g1 = greedy.submit(new Request("r1", rider1, T0)).get(0);
        Offer g2 = greedy.submit(new Request("r2", rider2, T0)).get(0);
        assertEquals("dA", g1.driverId(), "greedy gives rider 1 its nearest driver");
        assertEquals("dB", g2.driverId(), "and rider 2 the far one");

        City b = city(east(1_000), east(2_500));
        CityDispatcher batched = dispatcher(b, Mode.BATCHED);
        assertTrue(batched.submit(new Request("r1", rider1, T0)).isEmpty(), "batched mode waits for the batch");
        assertTrue(batched.submit(new Request("r2", rider2, T0)).isEmpty());
        List<Offer> offers = batched.tick();
        assertEquals(2, offers.size());
        assertEquals("dB", offers.stream().filter(o -> o.tripId().equals("r1")).findFirst().orElseThrow().driverId());
        long batchedTotal = offers.stream().mapToLong(Offer::etaSeconds).sum();
        long greedyTotal = g1.etaSeconds() + g2.etaSeconds();
        assertTrue(batchedTotal < greedyTotal, "batched " + batchedTotal + " s vs greedy " + greedyTotal + " s");
        assertEquals(1, batched.batches());
    }

    @Test
    void ridersWhoWaitTooLongWithoutAnOfferGiveUp() {
        City c = city();
        CityDispatcher d = dispatcher(c, Mode.GREEDY);
        assertTrue(d.submit(new Request("t1", ORIGIN, T0)).isEmpty(), "no driver at all");
        c.clock().advance(Duration.ofSeconds(120));
        assertEquals("t1", d.abandon(Duration.ofSeconds(120)).get(0).tripId());
        assertEquals(0, d.waitingCount());
    }

    // ------------------------------------------------------------ ETA

    @Test
    void etaIsRoutedThenCachedThenStaleThenFallsBack() {
        City c = city();
        EtaService eta = c.eta();
        GeoPoint to = east(0);
        GeoPoint from = east(2_000);
        EtaService.Eta routed = eta.eta(from, to);
        assertEquals(Source.ROUTED, routed.source());
        assertEquals(Source.CACHED, eta.eta(east(2_100), to).source(), "same destination: one tree serves all");
        assertEquals(1, eta.routerCalls());

        eta.routerDown(true);
        c.clock().advance(Duration.ofSeconds(61));
        EtaService.Eta stale = eta.eta(from, to);
        assertEquals(Source.STALE_CACHE, stale.source());
        assertEquals(routed.seconds(), stale.seconds(), "an old tree is still a good answer");
        assertEquals(Source.FALLBACK, eta.eta(from, east(-3_000)).source(), "no tree for this pickup");

        c.clock().advance(Duration.ofMinutes(10));
        assertEquals(Source.FALLBACK, eta.eta(from, to).source(), "too old to trust");
        assertEquals(Source.FALLBACK, eta.eta(new GeoPoint(48.1, 11.6), to).source(), "outside the graph");
    }

    @Test
    void theBreakerStopsCallingADeadRouterUntilTheCooldownEnds() {
        City c = city();
        EtaService eta = c.eta();
        eta.routerDown(true);
        for (int i = 0; i < 10; i++) {
            eta.eta(east(2_000), east(-i * 600.0));
        }
        assertEquals(3, eta.routerCalls(), "three failures open the breaker; later ETAs do not try");
        assertEquals(1, eta.breakerOpens());
        eta.routerDown(false);
        c.clock().advance(Duration.ofSeconds(10));
        assertEquals(Source.ROUTED, eta.eta(east(2_000), east(0)).source(), "half-open: one try, it works");
        assertEquals(4, eta.routerCalls());
    }

    @Test
    void roadGraphEdgesCostHalfTheEdgeAtEachEndsSpeed() {
        RoadGraph g = new RoadGraph(new GeoPoint(52.50, 13.38), new GeoPoint(52.54, 13.42), 500,
                p -> p.lon() < 13.40 ? 15 : 30);
        GeoPoint pickup = new GeoPoint(52.52, 13.40);
        int[] tree = g.secondsTo(g.cellOf(pickup));
        int slow = g.cellOf(new GeoPoint(52.52, 13.385)); // about 1 km west, in the 15 km/h half
        int fast = g.cellOf(new GeoPoint(52.52, 13.415)); // about 1 km east, at 30 km/h
        assertTrue(tree[slow] > tree[fast] * 3 / 2, "same distance, the congested side takes longer: "
                + tree[slow] + " s vs " + tree[fast] + " s");
        assertEquals(0, tree[g.cellOf(pickup)]);
    }
}
