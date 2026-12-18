package com.tutorials.degradation.sim;

import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.backend.FaultSchedule;
import com.tutorials.degradation.core.BrownoutController;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.FeatureFlags;
import com.tutorials.degradation.core.Rand;
import com.tutorials.degradation.core.Router;
import com.tutorials.degradation.engine.PageRequest;
import com.tutorials.degradation.engine.PageService;
import com.tutorials.degradation.engine.VirtualCalls;
import com.tutorials.degradation.metrics.LatencyHistogram;
import com.tutorials.degradation.model.Dependency;
import com.tutorials.degradation.model.Page;
import com.tutorials.degradation.model.PageStatus;
import com.tutorials.degradation.model.Source;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Drives the real page code on a virtual clock with a modelled workload and a
 * deterministic fault schedule, and reports what users would have seen: page success rate,
 * fully rendered versus degraded pages, revenue-weighted availability and p50/p95/p99.
 *
 * <p>Each region has a fixed pool of page workers (threads). A page holds a worker for its
 * whole duration, including the time it spends waiting for dependencies, so slow
 * dependencies use up workers (Little's law: busy workers = arrival rate x page latency).
 * When every worker is busy, requests queue; a request whose budget runs out in the queue
 * fails without being started. This is how a slow dependency, or an expensive fallback,
 * turns into failed pages for everyone.
 *
 * @author Animesh Kumar Dubey
 */
public final class ChaosSimulation {

    /**
     * Totals for one region.
     *
     * @param pages      pages requested
     * @param full       fully rendered
     * @param degraded   served with fallbacks
     * @param failed     not served
     * @param revenuePct revenue-weighted availability in percent
     * @param p99Ms      p99 page latency
     * @param maxLevel   highest brownout level
     * @param levelChanges brownout level changes
     */
    public record RegionResult(long pages, long full, long degraded, long failed, double revenuePct, double p99Ms,
                               int maxLevel, long levelChanges) {
    }

    /**
     * One second of one region.
     *
     * @param second     second since start
     * @param pages      pages completed
     * @param failed     failed
     * @param full       fully rendered
     * @param revenuePct revenue-weighted availability in percent
     * @param p95Ms      p95 latency
     * @param level      brownout level at the end of the second
     * @param dbUtil     busiest database shard's offered load / capacity
 * @param cpuUtil    page-tier CPU offered load / capacity
     * @param readOnly   true if the region was read-only at the end of the second
     */
    public record Second(int second, long pages, long failed, long full, double revenuePct, double p95Ms, int level,
                         double dbUtil, double cpuUtil, boolean readOnly) {
    }

    /**
     * Result of one run.
     *
     * @param name          configuration name
     * @param pages         pages requested
     * @param full          fully rendered
     * @param degraded      served with fallbacks
     * @param failed        not served
     * @param shed          failed fast without doing work: the budget ran out in the worker
 *                      queue, or the CPU backlog was already longer than the budget
     * @param successPct    served / requested, percent
     * @param fullPct       fully rendered, percent
     * @param degradedPct   degraded, percent
     * @param revenuePct    revenue-weighted availability, percent
     * @param p50Ms         median page latency (failed pages included at their latency)
     * @param p95Ms         p95
     * @param p99Ms         p99
     * @param levelChanges  brownout level changes, all controllers
     * @param breakerOpens  breaker openings, all breakers
     * @param staleServed   components served stale
     * @param staticServed  components served from a static default
     * @param hidden        components hidden
     * @param regions       per-region totals
     * @param seconds       per-region timeline
     */
    public record Result(String name, long pages, long full, long degraded, long failed, long shed,
                         double successPct, double fullPct, double degradedPct, double revenuePct, double p50Ms,
                         double p95Ms, double p99Ms, long levelChanges, long breakerOpens, long staleServed,
                         long staticServed, long hidden, Map<String, RegionResult> regions,
                         Map<String, List<Second>> seconds,
                         Map<String, List<BrownoutController.Change>> levelHistory) {
    }

    /** Sees every finished page and when it was sent. */
    @FunctionalInterface
    public interface PageObserver {
        /**
         * @param page       the page
         * @param sentMicros when it was sent (arrival is {@code sentMicros - page.latencyMicros()})
         */
        void seen(Page page, long sentMicros);
    }

    private static final class Waiting {
        final PageRequest req;
        final long arrival;
        boolean started;
        boolean clientGone;

        Waiting(PageRequest req, long arrival) {
            this.req = req;
            this.arrival = arrival;
        }
    }

    private static final class Pool {
        int free;
        final ArrayDeque<Waiting> queue = new ArrayDeque<>();

        Pool(int workers) {
            this.free = workers;
        }
    }

    private static final class Acc {
        long pages;
        long full;
        long degraded;
        long failed;
        double revenue;
        long[] lat = new long[64];
        int n;

        void add(Page p) {
            pages++;
            switch (p.status()) {
                case FULL -> full++;
                case DEGRADED -> degraded++;
                case FAILED -> failed++;
                default -> throw new IllegalStateException();
            }
            revenue += p.revenueFraction();
            if (n == lat.length) {
                lat = Arrays.copyOf(lat, n * 2);
            }
            lat[n++] = p.latencyMicros();
        }

        double pct(double q) {
            if (n == 0) {
                return 0;
            }
            long[] s = Arrays.copyOf(lat, n);
            Arrays.sort(s);
            return s[Math.max(0, (int) Math.ceil(q * n) - 1)] / 1000.0;
        }
    }

    private ChaosSimulation() {
    }

    /**
     * Runs one configuration.
     *
     * @param name   configuration name
     * @param cfg    page service settings
     * @param w      workload
     * @param faults fault schedule
     * @return the result
     */
    public static Result run(String name, Config cfg, Workload w, List<Fault> faults) {
        return run(name, cfg, w, faults, null, null);
    }

    /**
     * Runs one configuration with observers.
     *
     * @param name      configuration name
     * @param cfg       page service settings
     * @param w         workload
     * @param faults    fault schedule
     * @param pageSeen  sees every finished page (may be null)
     * @param callsSeen sees every call (may be null)
     * @return the result
     */
    public static Result run(String name, Config cfg, Workload w, List<Fault> faults, PageObserver pageSeen,
                             PageService.CallObserver callsSeen) {
        List<String> regions = List.copyOf(w.rates().keySet());
        Rand rand = new Rand(cfg.seed);
        Map<String, Double> dbCap = new LinkedHashMap<>();
        for (String r : regions) {
            // catalogue and inventory each read one unit per page
            dbCap.put(r, w.rates().get(r) * 2.0 / cfg.shards * w.dbHeadroom());
        }
        Backends backends = new Backends(cfg, rand, new FaultSchedule(faults), dbCap);
        PageService svc = new PageService(cfg, regions, backends, new FeatureFlags(), null);
        svc.observeCalls(callsSeen);
        Map<String, Double> cpu = new LinkedHashMap<>();
        for (String r : regions) {
            cpu.put(r, w.rates().get(r) * svc.pageCpu(0) * w.headroom());
        }
        svc.modelCpu(cpu);
        VirtualCalls runner = new VirtualCalls(backends, cfg);
        EventLoop loop = new EventLoop();
        Router router = new Router(regions);
        Rand.Zipf zipf = new Rand.Zipf(w.skus(), w.zipf());
        Map<String, Pool> pools = new LinkedHashMap<>();
        for (String r : regions) {
            pools.put(r, new Pool(w.workers(r)));
        }
        int horizon = (int) (w.durationMicros() / 1_000_000) + 4;
        Map<String, Acc[]> perSecond = new LinkedHashMap<>();
        Map<String, Acc> perRegion = new LinkedHashMap<>();
        Map<String, int[]> levels = new LinkedHashMap<>();
        Map<String, boolean[]> readOnly = new LinkedHashMap<>();
        for (String r : regions) {
            Acc[] a = new Acc[horizon];
            for (int i = 0; i < horizon; i++) {
                a[i] = new Acc();
            }
            perSecond.put(r, a);
            perRegion.put(r, new Acc());
            levels.put(r, new int[horizon]);
            readOnly.put(r, new boolean[horizon]);
        }
        Acc all = new Acc();
        LatencyHistogram hist = new LatencyHistogram(1 << 18);
        long[] queueTimeouts = {0};
        long[] ids = {0};

        Consumer<Page> finish = page -> {
            svc.pageDone(page);
            all.add(page);
            perRegion.get(page.region()).add(page);
            int s = (int) Math.min(horizon - 1, loop.now() / 1_000_000);
            perSecond.get(page.region())[s].add(page);
            hist.record(page.latencyMicros());
            if ("queue_timeout".equals(page.failure()) || "shed".equals(page.failure())) {
                queueTimeouts[0]++;
            }
            if (pageSeen != null) {
                pageSeen.seen(page, loop.now());
            }
        };

        class Driver {
            void start(Pool pool, PageRequest req, long arrival, boolean clientGone) {
                pool.free--;
                Page page = svc.render(req, arrival, loop.now(), runner, loop::at);
                loop.at(arrival + page.latencyMicros(), () -> {
                    if (!clientGone) {
                        finish.accept(page);
                    }
                    pool.free++;
                    drain(pool);
                });
            }

            void drain(Pool pool) {
                while (pool.free > 0 && !pool.queue.isEmpty()) {
                    Waiting wt = pool.queue.poll();
                    if (cfg.deadlineCheckBeforeStart && wt.clientGone) {
                        continue; // its budget ran out while it queued: never started
                    }
                    wt.started = true;
                    start(pool, wt.req, wt.arrival, wt.clientGone);
                }
            }

            void arrive(String home) {
                long now = loop.now();
                if (now >= w.durationMicros()) {
                    return;
                }
                loop.at(now + rand.exponentialGapMicros(w.rate(home, now)), () -> arrive(home));
                String serving = router.route(home, rand.uniform());
                String sku = "sku-" + (zipf.sample(rand.uniform()) + 1);
                String user = "u-" + (1 + (int) (rand.uniform() * 100_000));
                PageRequest req = new PageRequest("r-" + (++ids[0]), serving, sku, user);
                Pool pool = pools.get(serving);
                if (pool.free > 0) {
                    start(pool, req, now, false);
                    return;
                }
                Waiting wt = new Waiting(req, now);
                pool.queue.add(wt);
                loop.at(now + cfg.budgetMicros, () -> {
                    if (!wt.started) {
                        wt.clientGone = true;
                        finish.accept(svc.failQueued(req, now, loop.now()));
                    }
                });
            }

            void tick() {
                long now = loop.now();
                svc.tick(now);
                int s = (int) (now / 1_000_000) - 1;
                if (s >= 0 && s < horizon) {
                    for (String r : regions) {
                        levels.get(r)[s] = svc.level(r);
                        readOnly.get(r)[s] = !svc.writable(r);
                    }
                }
                if (now < w.durationMicros() + 3_000_000L) {
                    loop.at(now + cfg.tickMicros, this::tick);
                }
            }
        }
        Driver d = new Driver();
        for (String r : regions) {
            loop.at(rand.exponentialGapMicros(w.rate(r, 0)), () -> d.arrive(r));
        }
        for (Workload.Evacuation e : w.evacuations()) {
            loop.at(e.atMicros(), () -> router.evacuate(e.region(), e.targets()));
        }
        loop.at(cfg.tickMicros, d::tick);
        loop.runUntil(w.durationMicros() + 3_500_000L);

        Map<String, RegionResult> regionResults = new LinkedHashMap<>();
        Map<String, List<Second>> seconds = new LinkedHashMap<>();
        long changes = 0;
        for (String r : regions) {
            Acc a = perRegion.get(r);
            var c = svc.controller(r);
            regionResults.put(r, new RegionResult(a.pages, a.full, a.degraded, a.failed, pct(a.revenue, a.pages),
                    a.pct(0.99), c.maxLevel(), c.changes()));
            if (cfg.brownoutPerRegion) {
                changes += c.changes();
            }
            List<Second> list = new ArrayList<>();
            int end = (int) (w.durationMicros() / 1_000_000);
            for (int s = 0; s < end; s++) {
                Acc x = perSecond.get(r)[s];
                list.add(new Second(s, x.pages, x.failed, x.full, pct(x.revenue, x.pages), x.pct(0.95),
                        levels.get(r)[s], round3(backends.dbUtilisation(r, s)), round3(svc.cpuQueue(r).utilisation(s)),
                        readOnly.get(r)[s]));
            }
            seconds.put(r, list);
        }
        Map<String, List<BrownoutController.Change>> history = new LinkedHashMap<>();
        if (!cfg.brownoutPerRegion) {
            changes = svc.controller(regions.get(0)).changes();
            history.put("global", svc.controller(regions.get(0)).history());
        } else {
            for (String r : regions) {
                history.put(r, svc.controller(r).history());
            }
        }
        long stale = 0;
        long stat = 0;
        long hidden = 0;
        for (Dependency dep : Dependency.PAGE) {
            stale += svc.components(dep, Source.STALE);
            stat += svc.components(dep, Source.STATIC);
            hidden += svc.components(dep, Source.HIDDEN);
        }
        return new Result(name, all.pages, all.full, all.degraded, all.failed, queueTimeouts[0],
                pct(all.pages - all.failed, all.pages), pct(all.full, all.pages), pct(all.degraded, all.pages),
                pct(all.revenue, all.pages), hist.percentileMicros(0.50) / 1000.0,
                hist.percentileMicros(0.95) / 1000.0, hist.percentileMicros(0.99) / 1000.0, changes,
                svc.breakers().opens(), stale, stat, hidden, regionResults, seconds, history);
    }

    static double pct(double part, double whole) {
        return whole == 0 ? 100.0 : Math.round(part / whole * 100_000.0) / 1000.0;
    }

    static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    /**
     * @param status page status
     * @return true when the page was served
     */
    static boolean served(PageStatus status) {
        return status != PageStatus.FAILED;
    }
}
