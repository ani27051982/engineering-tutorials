package com.tutorials.saga.loadtest;

import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.metrics.LatencyHistogram;
import com.tutorials.saga.orchestration.OrchestratorInstance;
import com.tutorials.saga.participants.Participant;
import com.tutorials.saga.participants.ShippingService;
import com.tutorials.saga.system.ConsistencyReport;
import com.tutorials.saga.system.SagaSystem;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;

/**
 * The deterministic load test: thousands of sagas per second through the real saga code
 * (bus, participants, orchestrator instances with leases and the saga log, or the
 * choreography tracker) on a virtual clock, with faults everywhere and one orchestrator
 * crashing in the middle.
 *
 * <p>Workload (see {@link Workload#standard()}): Poisson arrivals at 2,000 sagas/s for 20 s;
 * 1,000 products with Zipf popularity, the most popular one ({@code sku-0}, about 13% of
 * orders) has too little stock, so it sells out half way through (out-of-stock
 * compensations); 3% of cards are declined; inventory, payment and shipping answer
 * "unavailable" 1%, 2% and 3% of the time, and shipping is down completely from 8 s to
 * 9.5 s; 0.02% of orders have an address shipping can never book (poison sagas); the bus
 * drops 0.5% and duplicates 1% of deliveries, with log-normal delays that reorder
 * messages. 32 partitions over 4 orchestrator instances; {@code orch-2} crashes at 10 s and
 * restarts at 15 s. After the traffic stops the run continues for 60 s so retries finish.
 *
 * <p>The same seed gives the same numbers on every machine; they are also written to
 * {@code tests/regression/golden/load_test.json}.
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaSimulation {

    /**
     * The modelled traffic and faults.
     *
     * @param ratePerSec    saga arrivals per second
     * @param durationMs    traffic duration
     * @param drainMs       virtual time after the traffic, for retries to finish
     * @param skus          products
     * @param zipf          popularity skew exponent
     * @param hotStock      units of the most popular product
     * @param poisonRate    share of orders whose address can never be booked
     * @param crashAtMs     when {@code orch-2} crashes
     * @param restartAtMs   when it restarts
     * @param partitions    saga partitions
     * @param instances     orchestrator instances
     */
    public record Workload(double ratePerSec, long durationMs, long drainMs, int skus, double zipf, long hotStock,
                           double poisonRate, long crashAtMs, long restartAtMs, int partitions, int instances) {

        /** @return the workload of the README's table */
        public static Workload standard() {
            return new Workload(2_000, 20_000, 60_000, 1_000, 1.0, 6_000, 0.0002, 10_000, 15_000, 32, 4);
        }

        /**
         * @param seconds traffic duration
         * @return the same workload, shorter (for quick tests)
         */
        public Workload shorter(long seconds) {
            return new Workload(ratePerSec, seconds * 1000, drainMs, skus, zipf, hotStock * seconds * 1000 / durationMs,
                    poisonRate, crashAtMs * seconds * 1000 / durationMs, restartAtMs * seconds * 1000 / durationMs,
                    partitions, instances);
        }
    }

    /**
     * One row of the table.
     *
     * @param name       label
     * @param mode       coordination style
     * @param leaseTtlMs lease time to live
     * @param dedupe     participants deduplicate by message id
     */
    public record Config(String name, Mode mode, long leaseTtlMs, boolean dedupe) {
    }

    /**
     * The outcome of one configuration.
     *
     * @param config             label
     * @param sagas              sagas started
     * @param completed          ended COMPLETED
     * @param compensated        ended COMPENSATED (out of stock, declined, gave up before the pivot)
     * @param stuck              not ended when the run stopped
     * @param inconsistent       services disagree (must be 0 except the anti-pattern row)
     * @param p50Ms              median saga duration (ended sagas)
     * @param p95Ms              95th percentile
     * @param p99Ms              99th percentile
     * @param maxMs              slowest ended saga
     * @param messagesPerSaga    bus deliveries per saga, duplicates included
     * @param retries            commands resent (orchestration) or events re-published (choreography)
     * @param timeouts           step timeouts (orchestration)
     * @param duplicatesSkipped  messages answered from an inbox
     * @param dropped            deliveries lost by the bus
     * @param duplicated         deliveries doubled by the bus
     * @param resumed            sagas resumed from the log after a partition changed owner
     * @param orphanReplies      replies that arrived while their partition had no live owner
     * @param fencedWrites       saga log writes refused by fencing
     * @param takeoverMs         from the crash until every partition had a live owner again
     * @param partitionsBefore   partitions per instance before the crash
     * @param partitionsAfter    partitions per instance after the take-over
     * @param partitionsRestored partitions per instance after the restart
     * @param outOfStock         compensated because the product sold out
     * @param declined           compensated because the card was declined
     * @param stuckFlagged       sagas flagged by a sweeper
     * @param doubleCharges      sagas whose card was charged more than once
     * @param stockImbalance     units lost or invented
     */
    public record Result(String config, int sagas, int completed, int compensated, int stuck, int inconsistent,
                         double p50Ms, double p95Ms, double p99Ms, double maxMs, double messagesPerSaga, long retries,
                         long timeouts, long duplicatesSkipped, long dropped, long duplicated, long resumed,
                         long orphanReplies, long fencedWrites, long takeoverMs, List<Integer> partitionsBefore,
                         List<Integer> partitionsAfter, List<Integer> partitionsRestored, long outOfStock,
                         long declined, long stuckFlagged, long doubleCharges, long stockImbalance) {
    }

    private SagaSimulation() {
    }

    /** @return the four rows of the README's table */
    public static List<Config> configs() {
        return List.of(
                new Config("orchestration, lease 2 s", Mode.ORCHESTRATION, 2_000, true),
                new Config("orchestration, lease 10 s", Mode.ORCHESTRATION, 10_000, true),
                new Config("choreography", Mode.CHOREOGRAPHY, 2_000, true),
                new Config("orchestration, no dedupe", Mode.ORCHESTRATION, 2_000, false));
    }

    /** @return every row on the standard workload */
    public static List<Result> runAll() {
        List<Result> out = new ArrayList<>();
        for (Config c : configs()) {
            out.add(run(Workload.standard(), c));
        }
        return out;
    }

    /**
     * @param w workload
     * @return the saga configuration for a workload (before the row's own changes)
     */
    public static SagaConfig sagaConfig(Workload w) {
        SagaConfig c = SagaConfig.defaults();
        c.seed = 2026;
        c.partitions = w.partitions();
        c.instances = w.instances();
        c.drop = 0.005;
        c.duplicate = 0.01;
        c.minDelay = 300;
        c.medianDelay = 2_000;
        c.delaySigma = 1.0;
        c.inventoryTransient = 0.01;
        c.paymentTransient = 0.02;
        c.shippingTransient = 0.03;
        c.declineRate = 0.03;
        c.shippingOutageFrom = 8_000_000;
        c.shippingOutageTo = 9_500_000;
        c.inventoryService = 1_000;
        c.paymentService = 40_000;
        c.shippingService = 15_000;
        c.trace = false;
        return c;
    }

    /**
     * Runs one configuration.
     *
     * @param w   workload
     * @param row configuration
     * @return the outcome
     */
    public static Result run(Workload w, Config row) {
        SagaConfig cfg = sagaConfig(w);
        cfg.leaseTtl = row.leaseTtlMs() * 1000;
        cfg.dedupe = row.dedupe();
        SagaSystem sys = new SagaSystem(cfg, null);
        sys.inventory().stock("sku-0", w.hotStock());
        for (int i = 1; i < w.skus(); i++) {
            sys.inventory().stock("sku-" + i, 1_000_000);
        }
        sys.start();
        Scheduler s = sys.scheduler();
        double[] cdf = zipfCdf(w.skus(), w.zipf());
        SplittableRandom arrivals = new SplittableRandom(7);
        long end = w.durationMs() * 1000;
        long t = 0;
        int n = 0;
        while (true) {
            t += Math.max(1, Math.round(-Math.log(1 - arrivals.nextDouble()) / w.ratePerSec() * 1e6));
            if (t >= end) {
                break;
            }
            int sku = pick(cdf, arrivals.nextDouble());
            int qty = 1 + arrivals.nextInt(3);
            long amount = 500 + arrivals.nextInt(19_500);
            String address = arrivals.nextDouble() < w.poisonRate() ? ShippingService.POISON_ADDRESS : null;
            OrderDetails o = new OrderDetails("o-" + (++n), "sku-" + sku, qty, amount, "tok_ok", address);
            s.at(t, () -> sys.startSaga(row.mode(), o));
        }
        long crashAt = w.crashAtMs() * 1000;
        long restartAt = w.restartAtMs() * 1000;
        List<List<Integer>> snapshots = new ArrayList<>();
        long[] takeover = {-1};
        s.at(crashAt - 1, () -> snapshots.add(ownedPerInstance(sys)));
        s.at(crashAt, () -> {
            sys.cluster().crash("orch-2");
            probeTakeover(sys, crashAt, takeover);
        });
        s.at(restartAt - 1, () -> snapshots.add(ownedPerInstance(sys)));
        s.at(restartAt, () -> sys.cluster().restart("orch-2"));
        s.runUntil(end + w.drainMs() * 1000);
        snapshots.add(ownedPerInstance(sys));

        ConsistencyReport rep = sys.check();
        LatencyHistogram d = sys.durations(row.mode());
        long retries = row.mode() == Mode.ORCHESTRATION
                ? sys.cluster().instances().stream().mapToLong(OrchestratorInstance::retries).sum()
                : sys.tracker().republished();
        long timeouts = sys.cluster().instances().stream().mapToLong(OrchestratorInstance::timeouts).sum();
        long resumed = sys.cluster().instances().stream().mapToLong(OrchestratorInstance::resumed).sum();
        long dups = 0;
        for (Participant p : List.of(sys.inventory(), sys.payment(), sys.shipping())) {
            dups += p.duplicatesSkipped();
        }
        long outOfStock = 0;
        long declined = 0;
        long doubleCharges = 0;
        long flagged = 0;
        for (var r : sys.allSagas()) {
            if (r.reason != null && r.reason.contains("out of stock")) {
                outOfStock++;
            }
            if (r.reason != null && r.reason.contains("declined")) {
                declined++;
            }
            if (sys.payment().chargesFor(r.sagaId) > 1) {
                doubleCharges++;
            }
            if (r.stuck) {
                flagged++;
            }
        }
        return new Result(row.name(), n, rep.completed(), rep.compensated(), rep.open(), rep.inconsistent(),
                d.percentileMicros(0.50) / 1000.0, d.percentileMicros(0.95) / 1000.0,
                d.percentileMicros(0.99) / 1000.0, d.percentileMicros(1.0) / 1000.0,
                Math.round(sys.bus().delivered() * 100.0 / n) / 100.0, retries, timeouts, dups, sys.bus().dropped(),
                sys.bus().duplicated(), resumed, sys.cluster().orphanReplies(), sys.log().fencedWrites(),
                takeover[0] < 0 ? -1 : takeover[0] / 1000, snapshots.get(0), snapshots.get(1), snapshots.get(2),
                outOfStock, declined, flagged, doubleCharges, rep.stockImbalance());
    }

    private static void probeTakeover(SagaSystem sys, long crashAt, long[] takeover) {
        sys.scheduler().schedule(10_000, () -> {
            boolean all = true;
            for (Map.Entry<Integer, String> e : sys.cluster().ownership().entrySet()) {
                if (e.getValue().equals("-")) {
                    all = false;
                    break;
                }
            }
            if (all) {
                takeover[0] = sys.scheduler().now() - crashAt;
            } else {
                probeTakeover(sys, crashAt, takeover);
            }
        });
    }

    private static List<Integer> ownedPerInstance(SagaSystem sys) {
        Map<String, Integer> by = new TreeMap<>();
        for (OrchestratorInstance i : sys.cluster().instances()) {
            by.put(i.id(), 0);
        }
        for (String owner : sys.cluster().ownership().values()) {
            if (!owner.equals("-")) {
                by.merge(owner, 1, Integer::sum);
            }
        }
        return new ArrayList<>(by.values());
    }

    private static double[] zipfCdf(int n, double s) {
        double[] cdf = new double[n];
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += 1 / Math.pow(i + 1, s);
            cdf[i] = sum;
        }
        for (int i = 0; i < n; i++) {
            cdf[i] /= sum;
        }
        return cdf;
    }

    private static int pick(double[] cdf, double u) {
        int lo = 0;
        int hi = cdf.length - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (cdf[mid] < u) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }
}
