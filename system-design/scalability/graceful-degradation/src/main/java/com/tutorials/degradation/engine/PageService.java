package com.tutorials.degradation.engine;

import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.core.Breaker;
import com.tutorials.degradation.core.BreakerRegistry;
import com.tutorials.degradation.core.BrownoutController;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.DependencySpec;
import com.tutorials.degradation.core.FeatureFlags;
import com.tutorials.degradation.core.Hashing;
import com.tutorials.degradation.core.Levels;
import com.tutorials.degradation.core.RecsFallback;
import com.tutorials.degradation.core.ServiceQueue;
import com.tutorials.degradation.core.StaleCache;
import com.tutorials.degradation.core.WritePathMonitor;
import com.tutorials.degradation.http.Json;
import com.tutorials.degradation.metrics.Metrics;
import com.tutorials.degradation.model.Component;
import com.tutorials.degradation.model.Dependency;
import com.tutorials.degradation.model.Page;
import com.tutorials.degradation.model.PageStatus;
import com.tutorials.degradation.model.Source;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * Renders product pages and degrades them gracefully. The same code runs on the virtual
 * clock (simulation, worked examples) and on real threads (HTTP service); only the
 * {@link CallRunner} and the way delayed effects are applied differ.
 *
 * <p>One render, in order:
 * <ol>
 *   <li>The deadline is {@code arrival + budget}; time spent queueing has already used part
 *       of it. The brownout level of the serving region (or the fleet) is read.</li>
 *   <li>For every page dependency: skip it if a kill switch is off, if the level drops it,
 *       if no budget is left, or if its breaker is open. Otherwise call it with a timeout of
 *       {@code min(its own timeout, deadline - reserve - now)}.</li>
 *   <li>All calls start together; the page waits for each until its own timeout.</li>
 *   <li>Every component that is not live gets its fallback: a stale copy within its bound
 *       (marked with its age), a static default, an approximation, or nothing (hidden). The
 *       catalogue is the only component without which the page fails.</li>
 *   <li>Effects of the calls (breaker outcomes, cache refills) apply at the time each call
 *       ended, through {@link Deferred}.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class PageService {

    /** Applies an effect at a given time (now in real mode, scheduled in the simulation). */
    public interface Deferred {
        /**
         * @param micros when
         * @param effect what
         */
        void at(long micros, Runnable effect);
    }

    /** Sees every call a page made (the simulation counts calls to a broken shard with it). */
    public interface CallObserver {
        /**
         * @param req     page request
         * @param shard   shard of the SKU
         * @param outcome what the call did
         * @param start   when it started
         */
        void observe(PageRequest req, int shard, CallRunner.Outcome outcome, long start);
    }

    /** Why a call was not made or how it ended, as metric labels. */
    public static final List<String> CALL_OUTCOMES = List.of("ok", "error", "timeout", "skipped_breaker",
            "skipped_level", "skipped_flag", "skipped_budget");

    private static final int OK = 0;
    private static final int ERROR = 1;
    private static final int TIMEOUT = 2;
    private static final int SKIP_BREAKER = 3;
    private static final int SKIP_LEVEL = 4;
    private static final int SKIP_FLAG = 5;
    private static final int SKIP_BUDGET = 6;

    private final Config cfg;
    private final List<String> regions;
    private final Backends backends;
    private final FeatureFlags flags;
    private final Consumer<String> log;
    private final Map<String, EnumMap<Dependency, StaleCache>> caches = new LinkedHashMap<>();
    private final BreakerRegistry breakers;
    private final Map<String, BrownoutController> brownouts = new LinkedHashMap<>();
    private final BrownoutController global;
    private final Map<String, WritePathMonitor> writes = new LinkedHashMap<>();
    private final LongAdder[][] calls = new LongAdder[Dependency.values().length][CALL_OUTCOMES.size()];
    private final LongAdder[][] sources = new LongAdder[Dependency.values().length][Source.values().length];
    private final Map<String, LongAdder[]> pagesByStatus = new LinkedHashMap<>();
    private final Map<String, DoubleAdder> revenue = new LinkedHashMap<>();
    private Metrics metrics;
    private CallObserver observer;
    private Map<String, ServiceQueue> cpu;

    /**
     * @param cfg      settings
     * @param regions  regions served
     * @param backends fake dependencies
     * @param flags    kill switches
     * @param log      receives JSON log lines (breaker and level changes); may be null
     */
    public PageService(Config cfg, List<String> regions, Backends backends, FeatureFlags flags, Consumer<String> log) {
        this.cfg = cfg;
        this.regions = List.copyOf(regions);
        this.backends = backends;
        this.flags = flags;
        this.log = log;
        this.breakers = new BreakerRegistry(cfg, this::breakerChanged);
        this.global = new BrownoutController("global", cfg);
        for (String r : regions) {
            EnumMap<Dependency, StaleCache> m = new EnumMap<>(Dependency.class);
            for (Dependency d : Dependency.PAGE) {
                m.put(d, new StaleCache(cfg.cacheCapacity));
            }
            caches.put(r, m);
            brownouts.put(r, new BrownoutController(r, cfg));
            writes.put(r, new WritePathMonitor(cfg));
            LongAdder[] s = new LongAdder[PageStatus.values().length];
            for (int i = 0; i < s.length; i++) {
                s[i] = new LongAdder();
            }
            pagesByStatus.put(r, s);
            revenue.put(r, new DoubleAdder());
        }
        for (LongAdder[] row : calls) {
            for (int i = 0; i < row.length; i++) {
                row[i] = new LongAdder();
            }
        }
        for (LongAdder[] row : sources) {
            for (int i = 0; i < row.length; i++) {
                row[i] = new LongAdder();
            }
        }
    }

    /**
     * Turns on the page-tier CPU model (simulation only; the HTTP service uses real CPUs):
     * each page needs {@code pageCpuUnits} plus the CPU units of every dependency it calls,
     * served by one queue per region at the given throughput. Dropping optional widgets
     * (brownout) lowers the cost per page, which is what makes a brownout restore capacity.
     *
     * @param unitsPerSecond region to CPU units per second
     */
    public void modelCpu(Map<String, Double> unitsPerSecond) {
        Map<String, ServiceQueue> m = new LinkedHashMap<>();
        unitsPerSecond.forEach((r, u) -> m.put(r, new ServiceQueue(u)));
        this.cpu = m;
        double tickSeconds = cfg.tickMicros / 1e6;
        for (Map.Entry<String, BrownoutController> e : brownouts.entrySet()) {
            double cap = unitsPerSecond.getOrDefault(e.getKey(), 0.0) * tickSeconds;
            e.getValue().loadModel((lvl, n) -> cap <= 0 ? Double.NaN : n * pageCpu(lvl) / cap);
        }
        double total = unitsPerSecond.values().stream().mapToDouble(Double::doubleValue).sum() * tickSeconds;
        global.loadModel((lvl, n) -> total <= 0 ? Double.NaN : n * pageCpu(lvl) / total);
    }

    /**
     * @param level brownout level
     * @return CPU units of a page at that level (every dependency it would call)
     */
    public double pageCpu(int level) {
        double cost = cfg.pageCpuUnits;
        for (Dependency d : Dependency.PAGE) {
            if (!Levels.dropped(level, d)) {
                cost += cfg.spec(d).cpuUnits();
            }
        }
        return cost;
    }

    /**
     * @param region region
     * @return its CPU queue in the simulation, or null
     */
    public ServiceQueue cpuQueue(String region) {
        return cpu == null ? null : cpu.get(region);
    }

    /**
     * @param observer sees every call (may be null)
     */
    public void observeCalls(CallObserver observer) {
        this.observer = observer;
    }

    /**
     * Renders one page.
     *
     * @param req      the request
     * @param arrival  when it arrived (the budget counts from here)
     * @param start    when a worker picked it up
     * @param runner   makes the calls
     * @param deferred applies call effects at the time each call ended
     * @return the page; the caller reports it with {@link #pageDone} when it is sent
     */
    public Page render(PageRequest req, long arrival, long start, CallRunner runner, Deferred deferred) {
        String region = req.region();
        long deadline = arrival + cfg.budgetMicros - cfg.reserveMicros;
        int level = level(region);
        int shard = Hashing.shard(req.sku(), cfg.shards);
        ServiceQueue cpuQueue = cpu == null ? null : cpu.get(region);
        if (cpuQueue != null && cfg.deadlineCheckBeforeStart && start + cpuQueue.backlogMicros(start) >= deadline) {
            return failFast(req, arrival, start + cfg.overheadMicros, "shed");
        }
        EnumMap<Dependency, Component> comps = new EnumMap<>(Dependency.class);
        EnumMap<Dependency, String> reasons = new EnumMap<>(Dependency.class);
        List<CallRunner.Call> toCall = new ArrayList<>();
        for (Dependency d : Dependency.PAGE) {
            String skip = null;
            int counter = -1;
            if (!flags.enabled(d, region)) {
                skip = "kill_switch";
                counter = SKIP_FLAG;
            } else if (Levels.dropped(level, d)) {
                skip = "level_" + level;
                counter = SKIP_LEVEL;
            } else {
                String key = null;
                if (cfg.breakers) {
                    key = breakers.key(d, region, shard);
                    if (!breakers.get(key).allow(start)) {
                        skip = "breaker_open";
                        counter = SKIP_BREAKER;
                    }
                }
                if (skip == null) {
                    long timeout = cfg.perCallTimeouts ? cfg.spec(d).timeoutMicros() : Long.MAX_VALUE / 4;
                    toCall.add(new CallRunner.Call(d, timeout, deadline, key));
                }
            }
            if (skip != null) {
                reasons.put(d, skip);
                calls[d.ordinal()][counter].increment();
            }
        }
        long callStart = start + cfg.overheadMicros / 2;
        if (cpuQueue != null) {
            double cost = cfg.pageCpuUnits;
            for (CallRunner.Call c : toCall) {
                cost += cfg.spec(c.dependency()).cpuUnits();
            }
            callStart = start + cpuQueue.admit(start, cost) + cfg.overheadMicros / 2;
        }
        if (deadline - callStart <= 0 && !toCall.isEmpty()) {
            for (CallRunner.Call c : toCall) {
                reasons.put(c.dependency(), "no_budget");
                calls[c.dependency().ordinal()][SKIP_BUDGET].increment();
                if (c.breakerKey() != null) {
                    breakers.get(c.breakerKey()).release();
                }
            }
            toCall.clear();
        }
        List<CallRunner.Outcome> outcomes = toCall.isEmpty() ? List.of() : runner.run(req, shard, toCall, callStart);
        long callsEnd = callStart;
        for (CallRunner.Outcome o : outcomes) {
            Dependency d = o.call().dependency();
            callsEnd = Math.max(callsEnd, o.endMicros());
            if (observer != null) {
                observer.observe(req, shard, o, callStart);
            }
            boolean ok = o.kind() == CallRunner.Kind.OK;
            calls[d.ordinal()][ok ? OK : o.kind() == CallRunner.Kind.ERROR ? ERROR : TIMEOUT].increment();
            String key = o.call().breakerKey();
            StaleCache cache = caches.get(region).get(d);
            Object value = o.value();
            long end = o.endMicros();
            // Only what a fallback may read later is kept. It is stamped with the time the call was
            // sent, not the time its answer arrived: a slow answer read before a price change must
            // not win over the newer answer that a faster call already stored.
            boolean keep = ok && cfg.spec(d).staleBoundMicros() > 0;
            deferred.at(end, () -> {
                if (key != null) {
                    breakers.get(key).record(end, ok);
                }
                if (keep) {
                    cache.put(req.sku(), value, o.sentMicros());
                }
            });
            if (ok) {
                comps.put(d, Component.live(d, present(d, value, false)));
            } else {
                reasons.put(d, o.kind() == CallRunner.Kind.ERROR ? "error" : "timeout");
            }
        }
        long end = callsEnd;
        for (Dependency d : Dependency.PAGE) {
            if (!comps.containsKey(d)) {
                long[] fbEnd = {callsEnd};
                comps.put(d, fallback(d, reasons.get(d), req, callsEnd, deadline, runner, fbEnd));
                end = Math.max(end, fbEnd[0]);
            }
        }
        long latency = end + cfg.overheadMicros / 2 - arrival;
        return assemble(req, shard, level, comps, latency);
    }

    private Page assemble(PageRequest req, int shard, int level, EnumMap<Dependency, Component> comps, long latency) {
        boolean readOnly = !writable(req.region());
        PageStatus status;
        String failure = null;
        boolean allLive = true;
        Dependency firstMissing = null;
        for (Component c : comps.values()) {
            sources[c.dependency().ordinal()][c.source().ordinal()].increment();
            if (c.source() != Source.LIVE) {
                allLive = false;
                if (firstMissing == null) {
                    firstMissing = c.dependency();
                }
            }
        }
        if (!cfg.fallbacks && !allLive) {
            status = PageStatus.FAILED;
            failure = firstMissing.label() + "_" + comps.get(firstMissing).reason();
        } else if (comps.get(Dependency.CATALOGUE).source() == Source.MISSING) {
            status = PageStatus.FAILED;
            failure = "catalogue_missing";
        } else if (allLive && !readOnly) {
            status = PageStatus.FULL;
        } else {
            status = PageStatus.DEGRADED;
        }
        if (latency > cfg.budgetMicros && status != PageStatus.FAILED) {
            status = PageStatus.FAILED; // the client gave up; the work was wasted
            failure = "client_timeout";
        }
        Component price = comps.get(Dependency.PRICE);
        boolean priceOk = price.source() == Source.LIVE || price.source() == Source.STALE;
        boolean inStock = !isUnavailable(comps.get(Dependency.INVENTORY));
        boolean buyable = status != PageStatus.FAILED && !readOnly && priceOk && inStock;
        double value = 0;
        if (status != PageStatus.FAILED) {
            for (Component c : comps.values()) {
                Dependency d = c.dependency();
                boolean buyBox = d == Dependency.PRICE || d == Dependency.INVENTORY;
                if (!buyBox || buyable) {
                    value += d.revenueShare() * c.source().valueFraction();
                }
            }
        }
        return new Page(req.sku(), req.region(), shard, level, status, failure, readOnly, buyable, comps, latency,
                value);
    }

    private static boolean isUnavailable(Component inventory) {
        return inventory.value() instanceof Map<?, ?> m && Boolean.FALSE.equals(m.get("orderable"));
    }

    /**
     * A request that waited for a worker until its budget ran out: it is failed without
     * being started (starting it would only waste a worker on an answer nobody waits for).
     *
     * @param req     the request
     * @param arrival when it arrived
     * @param now     now
     * @return the failed page
     */
    public Page failQueued(PageRequest req, long arrival, long now) {
        return failFast(req, arrival, now, "queue_timeout");
    }

    private Page failFast(PageRequest req, long arrival, long now, String why) {
        return new Page(req.sku(), req.region(), Hashing.shard(req.sku(), cfg.shards), level(req.region()),
                PageStatus.FAILED, why, !writable(req.region()), false, new EnumMap<>(Dependency.class),
                now - arrival, 0);
    }

    private Component fallback(Dependency d, String reason, PageRequest req, long at, long deadline,
                               CallRunner runner, long[] end) {
        if (!cfg.fallbacks) {
            return new Component(d, Source.MISSING, reason, null, 0);
        }
        String region = req.region();
        DependencySpec spec = cfg.spec(d);
        StaleCache cache = caches.get(region).get(d);
        return switch (d) {
            case CATALOGUE -> {
                StaleCache.Entry e = stale(cache, req.sku(), at, spec.staleBoundMicros());
                if (e != null) {
                    yield new Component(d, Source.STALE, reason, present(d, e.value(), false), e.age(at));
                }
                // the nightly job replaces the snapshot, so its age starts again every rebuild
                long snapshotAge = (cfg.snapshotAgeMicros + Math.max(0, at)) % cfg.snapshotRebuildMicros;
                if (cfg.staticSnapshot && snapshotAge <= cfg.snapshotBoundMicros) {
                    Map<String, Object> v = new LinkedHashMap<>(Backends.catalogue(req.sku()));
                    v.put("fromStaticSnapshot", true);
                    yield new Component(d, Source.STALE, reason, v, snapshotAge);
                }
                yield new Component(d, Source.MISSING, reason, null, 0);
            }
            case PRICE, REVIEWS -> {
                StaleCache.Entry e = stale(cache, req.sku(), at, spec.staleBoundMicros());
                if (e != null) {
                    yield new Component(d, Source.STALE, reason, present(d, e.value(), false), e.age(at));
                }
                yield new Component(d, d == Dependency.PRICE ? Source.MISSING : Source.HIDDEN, reason, null, 0);
            }
            case INVENTORY -> {
                StaleCache.Entry e = stale(cache, req.sku(), at, spec.staleBoundMicros());
                if (e != null) {
                    yield new Component(d, Source.APPROXIMATE, reason, present(d, e.value(), true), e.age(at));
                }
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("label", "availability confirmed at checkout");
                v.put("orderable", true);
                v.put("confirmAtCheckout", true);
                yield new Component(d, Source.APPROXIMATE, reason, v, 0);
            }
            case RECOMMENDATIONS -> {
                if (cfg.recsFallback == RecsFallback.STATIC_TOP_SELLERS) {
                    yield new Component(d, Source.STATIC, reason, Backends.topSellers(region), 0);
                }
                // The expensive fallback: an aggregate query on the shared product database.
                long q = backends.topSellersQuery(region, at);
                if (at + q <= deadline || !cfg.fallbackRespectsDeadline) {
                    end[0] = runner.elapse(at, q);
                    yield new Component(d, Source.STATIC, reason, Backends.topSellers(region), 0);
                }
                end[0] = runner.elapse(at, Math.max(0, deadline - at));
                yield new Component(d, Source.HIDDEN, reason + ",fallback_timeout", null, 0);
            }
            case PERSONALISATION -> new Component(d, Source.STATIC, reason, Map.of("segment", "generic"), 0);
            case ADS -> new Component(d, Source.HIDDEN, reason, null, 0);
            case SHIPPING -> new Component(d, Source.STATIC, reason, Map.of("label", "ships in 3 to 5 days"), 0);
            default -> throw new IllegalStateException("not a page dependency: " + d);
        };
    }

    private StaleCache.Entry stale(StaleCache cache, String key, long at, long bound) {
        StaleCache.Entry e = cache.get(key, at, bound);
        if (e != null && cfg.refreshCacheOnFallback) {
            // The bug: writing the served value back "fresh" restarts its age, so the
            // staleness bound never expires and a dead dependency's data lives forever.
            cache.put(key, e.value(), at);
        }
        return e;
    }

    /**
     * Turns a dependency's raw answer into what the page shows.
     *
     * @param d           dependency
     * @param value       raw value (a price, a stock count, a map or a list)
     * @param approximate true for inventory read from the cache
     * @return the value shown
     */
    Object present(Dependency d, Object value, boolean approximate) {
        if (d == Dependency.PRICE) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("amountMinor", value);
            m.put("currency", "USD");
            return m;
        }
        if (d == Dependency.INVENTORY) {
            int n = ((Number) value).intValue();
            int t = cfg.inventorySafeThreshold;
            Map<String, Object> m = new LinkedHashMap<>();
            if (!approximate) {
                m.put("label", n >= t ? "in stock" : n > 0 ? "only " + n + " left" : "out of stock");
                m.put("available", n);
                m.put("orderable", n > 0);
            } else {
                m.put("label", n >= t ? "in stock" : n > 0 ? "limited, confirmed at checkout" : "currently unavailable");
                m.put("orderable", n > 0);
                m.put("confirmAtCheckout", true);
            }
            return m;
        }
        return value;
    }

    /**
     * Reports a page that was sent (or failed): feeds the brownout controller and counters.
     *
     * @param page the page
     */
    public void pageDone(Page page) {
        boolean failed = page.status() == PageStatus.FAILED;
        controller(page.region()).observe(page.latencyMicros(), failed);
        pagesByStatus.get(page.region())[page.status().ordinal()].increment();
        revenue.get(page.region()).add(page.revenueFraction());
        Metrics m = metrics;
        if (m != null) {
            m.histogram("page_latency_seconds", "Product page latency by serving region", "region", page.region())
                    .record(page.latencyMicros());
        }
    }

    /**
     * Closes the brownout windows and probes the write path; call once per tick.
     *
     * @param now current time
     */
    public void tick(long now) {
        if (cfg.brownout) {
            for (BrownoutController c : cfg.brownoutPerRegion ? brownouts.values() : List.of(global)) {
                int before = c.level();
                int after = c.tick(now);
                if (before != after && log != null) {
                    BrownoutController.Window w = c.lastWindow();
                    Map<String, Object> line = new LinkedHashMap<>();
                    line.put("t", String.format(java.util.Locale.ROOT, "%.3f", now / 1e6));
                    line.put("level", "WARN");
                    line.put("msg", "brownout level changed");
                    line.put("region", c.name());
                    line.put("from", before);
                    line.put("to", after);
                    line.put("pages", w.pages());
                    line.put("errorRate", Math.round(w.errorRate() * 10_000) / 10_000.0);
                    line.put("p95Ms", w.p95Micros() / 1000.0);
                    line.put("dwellMs", c.dwellMicros() / 1000);
                    log.accept(Json.write(line));
                }
            }
        }
        DependencySpec cart = cfg.spec(Dependency.CART);
        for (String r : regions) {
            Backends.Sample s = backends.call(Dependency.CART, r, "probe", "probe", 0, now);
            boolean healthy = !s.error() && s.latencyMicros() <= cart.timeoutMicros();
            WritePathMonitor w = writes.get(r);
            if (w.probe(healthy) && log != null) {
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("t", String.format(java.util.Locale.ROOT, "%.3f", now / 1e6));
                line.put("level", "WARN");
                line.put("msg", w.available() ? "write path up: read-write" : "write path down: read-only mode");
                line.put("region", r);
                log.accept(Json.write(line));
            }
        }
    }

    private void breakerChanged(String key, Breaker.State from, Breaker.State to, long now) {
        if (log == null) {
            return;
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("t", String.format(java.util.Locale.ROOT, "%.3f", now / 1e6));
        line.put("level", to == Breaker.State.OPEN ? "WARN" : "INFO");
        line.put("msg", "breaker " + to.name().toLowerCase(java.util.Locale.ROOT));
        line.put("breaker", key);
        line.put("from", from.name());
        log.accept(Json.write(line));
    }

    /**
     * @param region serving region
     * @return the brownout level in force there
     */
    public int level(String region) {
        BrownoutController c = controller(region);
        return cfg.brownout || c.overridden() != null ? c.level() : 0;
    }

    /**
     * @param region serving region
     * @return the controller that decides its level (its own, or the global one)
     */
    public BrownoutController controller(String region) {
        if (!cfg.brownoutPerRegion) {
            return global;
        }
        BrownoutController c = brownouts.get(region);
        if (c == null) {
            throw new IllegalArgumentException("unknown region " + region);
        }
        return c;
    }

    /**
     * @param region region
     * @return false while the write path is down or switched off (read-only mode)
     */
    public boolean writable(String region) {
        WritePathMonitor w = writes.get(region);
        if (w == null) {
            throw new IllegalArgumentException("unknown region " + region);
        }
        return w.available() && flags.enabled(Dependency.CART, region);
    }

    /**
     * Registers every page metric on a registry and starts recording latencies into it.
     *
     * @param m the registry served on {@code /metrics}
     */
    public void registerMetrics(Metrics m) {
        this.metrics = m;
        m.computed("page_requests_total", "counter", "Product pages by serving region and outcome", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            pagesByStatus.forEach((r, s) -> {
                for (PageStatus st : PageStatus.values()) {
                    out.add(new Metrics.Sample(Map.of("region", r, "status", st.name().toLowerCase(java.util.Locale.ROOT)),
                            s[st.ordinal()].sum()));
                }
            });
            return out;
        });
        m.computed("page_dependency_calls_total", "counter", "Dependency calls by outcome, and calls skipped", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Dependency d : Dependency.PAGE) {
                for (int i = 0; i < CALL_OUTCOMES.size(); i++) {
                    long v = calls[d.ordinal()][i].sum();
                    if (v > 0) {
                        out.add(new Metrics.Sample(Map.of("dependency", d.label(), "outcome", CALL_OUTCOMES.get(i)), v));
                    }
                }
            }
            return out;
        });
        m.computed("page_components_total", "counter", "Page components by where they came from", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Dependency d : Dependency.PAGE) {
                for (Source s : Source.values()) {
                    long v = sources[d.ordinal()][s.ordinal()].sum();
                    if (v > 0) {
                        out.add(new Metrics.Sample(Map.of("dependency", d.label(), "source", s.label()), v));
                    }
                }
            }
            return out;
        });
        m.gauge("page_revenue_weighted_availability", "Share of expected page revenue kept, by region", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            pagesByStatus.forEach((r, s) -> {
                long n = 0;
                for (LongAdder a : s) {
                    n += a.sum();
                }
                out.add(new Metrics.Sample(Map.of("region", r), n == 0 ? 1.0 : revenue.get(r).sum() / n));
            });
            return out;
        });
        m.gauge("page_brownout_level", "Brownout level in force (0 full to 3 static catalogue)", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (String r : regions) {
                out.add(new Metrics.Sample(Map.of("region", r), level(r)));
            }
            return out;
        });
        m.computed("page_brownout_level_changes_total", "counter", "Brownout level changes", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (String r : regions) {
                out.add(new Metrics.Sample(Map.of("region", r), controller(r).changes()));
            }
            return out;
        });
        m.gauge("page_breaker_state", "Circuit breaker state: 0 closed, 1 half-open, 2 open", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Breaker b : breakers.all()) {
                int v = switch (b.state()) {
                    case CLOSED -> 0;
                    case HALF_OPEN -> 1;
                    case OPEN -> 2;
                };
                out.add(new Metrics.Sample(Map.of("breaker", b.key()), v));
            }
            return out;
        });
        m.computed("page_breaker_opens_total", "counter", "Times each breaker opened", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Breaker b : breakers.all()) {
                out.add(new Metrics.Sample(Map.of("breaker", b.key()), b.opens()));
            }
            return out;
        });
        m.gauge("page_write_path_available", "1 when cart and checkout work, 0 in read-only mode", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (String r : regions) {
                out.add(new Metrics.Sample(Map.of("region", r), writable(r) ? 1 : 0));
            }
            return out;
        });
    }

    /**
     * @param d       dependency
     * @param outcome one of {@link #CALL_OUTCOMES}
     * @return how many calls ended (or were skipped) that way
     */
    public long calls(Dependency d, String outcome) {
        return calls[d.ordinal()][CALL_OUTCOMES.indexOf(outcome)].sum();
    }

    /**
     * @param d dependency
     * @param s source
     * @return components served from that source
     */
    public long components(Dependency d, Source s) {
        return sources[d.ordinal()][s.ordinal()].sum();
    }

    /** @return the breakers */
    public BreakerRegistry breakers() {
        return breakers;
    }

    /**
     * @param region region
     * @param d      dependency
     * @return its last-known-good cache
     */
    public StaleCache cache(String region, Dependency d) {
        return caches.get(region).get(d);
    }

    /** @return the regions */
    public List<String> regions() {
        return regions;
    }

    /** @return the settings */
    public Config config() {
        return cfg;
    }

    /** @return the fake dependencies */
    public Backends backends() {
        return backends;
    }

    /** @return the kill switches */
    public FeatureFlags flags() {
        return flags;
    }

    /**
     * @param region region
     * @return pages and revenue so far: pages, full, degraded, failed, revenue sum
     */
    public Map<String, Object> regionStats(String region) {
        LongAdder[] s = pagesByStatus.get(region);
        Map<String, Object> m = new LinkedHashMap<>();
        long n = 0;
        for (PageStatus st : PageStatus.values()) {
            n += s[st.ordinal()].sum();
            m.put(st.name().toLowerCase(java.util.Locale.ROOT), s[st.ordinal()].sum());
        }
        m.put("pages", n);
        m.put("revenueWeightedAvailability", n == 0 ? 1.0 : Math.round(revenue.get(region).sum() / n * 10_000) / 10_000.0);
        return m;
    }
}
