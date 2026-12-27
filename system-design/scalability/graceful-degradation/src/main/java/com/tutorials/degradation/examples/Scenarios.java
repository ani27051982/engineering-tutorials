package com.tutorials.degradation.examples;

import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.core.BrownoutController;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.DependencySpec;
import com.tutorials.degradation.core.Granularity;
import com.tutorials.degradation.core.Rand;
import com.tutorials.degradation.core.RecsFallback;
import com.tutorials.degradation.core.StaleCache;
import com.tutorials.degradation.engine.CallRunner;
import com.tutorials.degradation.engine.CheckoutService;
import com.tutorials.degradation.engine.PageService;
import com.tutorials.degradation.http.Json;
import com.tutorials.degradation.loadtest.LoadSimulation;
import com.tutorials.degradation.model.Component;
import com.tutorials.degradation.model.Dependency;
import com.tutorials.degradation.model.Page;
import com.tutorials.degradation.model.PageStatus;
import com.tutorials.degradation.model.Source;
import com.tutorials.degradation.sim.ChaosSimulation;
import com.tutorials.degradation.sim.OversellSimulation;
import com.tutorials.degradation.sim.Workload;
import com.tutorials.degradation.sim.World;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The worked examples of the README. Each one runs on a virtual clock with a fixed seed and
 * returns a JSON-ready map; {@code make run-all} prints them and {@code make golden} writes
 * them to {@code tests/regression/golden/}, which the regression tests compare on every run.
 *
 * @author Animesh Kumar Dubey
 */
public final class Scenarios {

    private static List<ChaosSimulation.Result> loadResults;

    private Scenarios() {
    }

    /** @return scenario name to a function that runs it, in README order */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> m = new LinkedHashMap<>();
        m.put("fallback_matrix", Scenarios::fallbackMatrix);
        m.put("deadline_budget", Scenarios::deadlineBudget);
        m.put("expensive_fallback", Scenarios::expensiveFallback);
        m.put("brownout_hysteresis", Scenarios::brownoutHysteresis);
        m.put("consistency", Scenarios::consistency);
        m.put("partitioning", Scenarios::partitioning);
        m.put("load_test", Scenarios::loadTest);
        return m;
    }

    /**
     * Prints every worked example.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        for (Map.Entry<String, Supplier<Object>> e : all().entrySet()) {
            System.out.println("=== " + e.getKey() + " ===");
            System.out.println(Json.pretty(e.getValue().get()));
            System.out.println();
        }
    }

    // ------------------------------------------------------------------ helpers

    static double ms(long micros) {
        return Math.round(micros / 100.0) / 10.0;
    }

    static double r3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    static Map<String, Object> page(Page p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", p.status().name());
        if (p.failure() != null) {
            m.put("failure", p.failure());
        }
        m.put("httpStatus", p.status() == PageStatus.FAILED ? 503 : 200);
        m.put("latencyMs", ms(p.latencyMicros()));
        m.put("level", p.level());
        m.put("buyable", p.buyable());
        m.put("readOnly", p.readOnly());
        m.put("revenueFraction", r3(p.revenueFraction()));
        m.put("xDegraded", String.join(",", p.degradedParts()));
        return m;
    }

    static Map<String, Object> component(Component c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", c.source().label());
        if (c.reason() != null) {
            m.put("reason", c.reason());
        }
        if (c.source() == Source.STALE || c.ageMicros() > 0) {
            m.put("ageS", c.ageMicros() / 1_000_000);
        }
        return m;
    }

    // ------------------------------------------------------------------ 1. fallback matrix

    /**
     * Every dependency fails in turn; what does the page show for a hot SKU (cached) and a
     * cold one (never seen)? Plus the write path, a kill switch and level 3.
     *
     * @return the example
     */
    public static Map<String, Object> fallbackMatrix() {
        Config cfg = Config.defaults();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("budgetMs", ms(cfg.budgetMicros));
        List<Object> classes = new ArrayList<>();
        for (Dependency d : Dependency.values()) {
            DependencySpec s = cfg.spec(d);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dependency", d.label());
            m.put("criticality", d.criticality().name().toLowerCase(java.util.Locale.ROOT));
            m.put("timeoutMs", ms(s.timeoutMicros()));
            m.put("medianMs", ms(s.medianMicros()));
            m.put("revenueShare", d.revenueShare());
            m.put("staleBoundS", s.staleBoundMicros() / 1_000_000);
            m.put("fallback", d.fallback());
            classes.add(m);
        }
        out.put("dependencies", classes);
        List<Object> rows = new ArrayList<>();
        for (Dependency d : Dependency.PAGE) {
            World w = World.eu(cfg.copy());
            w.render("eu", "sku-1", 0.5);
            w.fault(Fault.errors("eu", d, 30, 10_000, 1.0));
            Page hot = w.render("eu", "sku-1", 90);
            Page cold = w.render("eu", "sku-777", 90.2);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("down", d.label());
            row.put("hotSku", Map.of("component", component(hot.components().get(d)), "page", page(hot)));
            row.put("coldSku", Map.of("component", component(cold.components().get(d)), "page", page(cold)));
            rows.add(row);
        }
        out.put("oneDependencyDown", rows);

        List<Object> extra = new ArrayList<>();
        Config noSnap = cfg.copy();
        noSnap.staticSnapshot = false;
        World w1 = World.eu(noSnap);
        w1.fault(Fault.errors("eu", Dependency.CATALOGUE, 30, 10_000, 1.0));
        extra.add(Map.of("case", "catalogue down, no static snapshot, SKU never cached", "page",
                page(w1.render("eu", "sku-777", 90))));
        World w2 = World.eu(cfg.copy());
        w2.render("eu", "sku-1", 0.5);
        w2.fault(Fault.errors("eu", Dependency.CART, 30, 10_000, 1.0));
        Page ro = w2.render("eu", "sku-1", 90);
        extra.add(Map.of("case", "cart (write path) down: read-only mode", "page", page(ro)));
        World w3 = World.eu(cfg.copy());
        w3.flags().set(Dependency.ADS, "eu", false);
        Page ks = w3.render("eu", "sku-1", 90);
        extra.add(Map.of("case", "kill switch: ads off in eu", "page", page(ks), "ads",
                component(ks.components().get(Dependency.ADS))));
        World w4 = World.eu(cfg.copy());
        w4.render("eu", "sku-1", 0.5);
        w4.pages().controller("eu").override(3, w4.now());
        Page l3 = w4.render("eu", "sku-1", 90);
        Map<String, Object> comps = new LinkedHashMap<>();
        l3.components().forEach((d, c) -> comps.put(d.label(), component(c)));
        extra.add(Map.of("case", "brownout level 3 (pinned): static catalogue only", "page", page(l3), "components",
                comps, "callsMade", w4.lastCalls().size()));
        out.put("otherCases", extra);
        return out;
    }

    // ------------------------------------------------------------------ 2. deadline budget

    /**
     * One page, reviews 100 ms slower than usual (past its 80 ms timeout) and
     * recommendations hung: parallel calls with per-call timeouts against the alternatives.
     *
     * @return the example
     */
    public static Map<String, Object> deadlineBudget() {
        Map<String, Object> out = new LinkedHashMap<>();
        Config base = Config.defaults();
        base.brownout = false; // one page at a time: keep the brownout controller out of it
        long sumTimeouts = 0;
        long maxTimeout = 0;
        for (Dependency d : Dependency.PAGE) {
            sumTimeouts += base.spec(d).timeoutMicros();
            maxTimeout = Math.max(maxTimeout, base.spec(d).timeoutMicros());
        }
        out.put("budgetMs", ms(base.budgetMicros));
        out.put("reserveMs", ms(base.reserveMicros));
        out.put("sumOfTimeoutsMs", ms(sumTimeouts));
        out.put("longestTimeoutMs", ms(maxTimeout));
        out.put("faults", List.of("reviews +100 ms (timeout 80 ms)", "recommendations hang (timeout 100 ms)"));
        Map<String, Object> variants = new LinkedHashMap<>();
        record Variant(String name, Config cfg, long queued) {
        }
        Config seq = base.copy();
        seq.parallelCalls = false;
        Config noTimeouts = base.copy();
        noTimeouts.perCallTimeouts = false;
        List<Variant> list = List.of(new Variant("parallel, per-call timeouts (the design)", base.copy(), 0),
                new Variant("sequential calls", seq, 0),
                new Variant("parallel, no per-call timeouts", noTimeouts, 0),
                new Variant("the design, after 150 ms in a queue", base.copy(), 150_000));
        for (Variant v : list) {
            World w = World.eu(v.cfg());
            w.render("eu", "sku-1", 0.5);
            w.fault(Fault.slow("eu", Dependency.REVIEWS, -1, 5, 100, 100));
            w.fault(Fault.hang("eu", Dependency.RECOMMENDATIONS, 5, 100));
            long start = 10_000_000L;
            Page p = w.render("eu", "sku-1", start, v.queued());
            long arrival = start - v.queued();
            List<Object> calls = new ArrayList<>();
            long callStart = start + v.cfg().overheadMicros / 2;
            long t = callStart;
            for (CallRunner.Outcome o : w.lastCalls()) {
                long s = v.cfg().parallelCalls ? callStart : t;
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("dependency", o.call().dependency().label());
                c.put("startMs", ms(s - arrival));
                c.put("endMs", ms(o.endMicros() - arrival));
                c.put("waitLimitMs", ms(o.call().giveUpAt(s) - s));
                c.put("outcome", o.kind().name().toLowerCase(java.util.Locale.ROOT));
                calls.add(c);
                t = o.endMicros();
            }
            Map<String, Object> comps = new LinkedHashMap<>();
            p.components().forEach((d, c) -> {
                if (c.source() != Source.LIVE) {
                    comps.put(d.label(), component(c));
                }
            });
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("page", page(p));
            m.put("calls", calls);
            m.put("notLive", comps);
            variants.put(v.name(), m);
        }
        out.put("variants", variants);
        return out;
    }

    // ------------------------------------------------------------------ 3. expensive fallback

    /**
     * Recommendations hang in eu for 10 s. Replace them with a precomputed list, or with an
     * aggregate query on the product database (with or without a budget)?
     *
     * @return the example
     */
    public static Map<String, Object> expensiveFallback() {
        Workload w = Workload.standard().with(Map.of("eu", 400.0), 40);
        List<Fault> faults = List.of(Fault.hang("eu", Dependency.RECOMMENDATIONS, 10, 20));
        Map<String, Config> configs = new LinkedHashMap<>();
        configs.put("static top sellers (the fix)", Config.defaults());
        Config db = Config.defaults();
        db.recsFallback = RecsFallback.DB_TOP_SELLERS;
        configs.put("database query within the budget", db);
        Config bug = db.copy();
        bug.fallbackRespectsDeadline = false;
        configs.put("database query, no budget (the bug)", bug);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workload", "eu only, 400 pages/s for 40 s; recommendations hang from 10 s to 20 s; database at 2.5x "
                + "normal load; top-sellers query costs " + db.dbFallbackUnits + " units (a page's normal reads: 2)");
        Map<String, Object> rows = new LinkedHashMap<>();
        configs.forEach((name, cfg) -> {
            ChaosSimulation.Result r = ChaosSimulation.run(name, cfg, w, faults);
            List<ChaosSimulation.Second> sec = r.seconds().get("eu");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("successPct", r.successPct());
            m.put("revenuePct", r.revenuePct());
            m.put("p99Ms", r.p99Ms());
            m.put("failed", r.failed());
            m.put("successDuringOutagePct", window(sec, 10, 20, true));
            m.put("successAfterOutagePct", window(sec, 20, 40, true));
            m.put("revenueDuringOutagePct", window(sec, 10, 20, false));
            double maxDb = 0;
            int maxLevel = 0;
            for (ChaosSimulation.Second s : sec) {
                maxDb = Math.max(maxDb, s.dbUtil());
                maxLevel = Math.max(maxLevel, s.level());
            }
            m.put("maxDbUtilisation", r3(maxDb));
            m.put("maxLevel", maxLevel);
            m.put("recoveredAtS", recoveredAt(sec, 20));
            m.put("successPctBySecond", sec.stream().map(s -> s.pages() == 0 ? 100.0
                    : Math.round((s.pages() - s.failed()) * 1000.0 / s.pages()) / 10.0).toList());
            m.put("dbUtilisationBySecond", sec.stream().map(s -> Math.round(s.dbUtil() * 100) / 100.0).toList());
            m.put("levelBySecond", sec.stream().map(ChaosSimulation.Second::level).toList());
            rows.put(name, m);
        });
        out.put("configurations", rows);
        return out;
    }

    static double window(List<ChaosSimulation.Second> sec, int from, int to, boolean success) {
        long pages = 0;
        long good = 0;
        double rev = 0;
        for (ChaosSimulation.Second s : sec) {
            if (s.second() >= from && s.second() < to) {
                pages += s.pages();
                good += s.pages() - s.failed();
                rev += s.revenuePct() * s.pages() / 100.0;
            }
        }
        if (pages == 0) {
            return 100.0;
        }
        return Math.round((success ? good : rev) * 100_000.0 / pages) / 1000.0;
    }

    /** First second at or after {@code from} from which every second has at least 99% served. */
    static int recoveredAt(List<ChaosSimulation.Second> sec, int from) {
        int at = -1;
        for (ChaosSimulation.Second s : sec) {
            if (s.second() < from) {
                continue;
            }
            boolean ok = s.pages() == 0 || (s.pages() - s.failed()) >= 0.99 * s.pages();
            if (ok && at < 0) {
                at = s.second();
            } else if (!ok) {
                at = -1;
            }
        }
        return at;
    }

    // ------------------------------------------------------------------ 4. brownout and hysteresis

    /**
     * A flash sale doubles us traffic for 25 s, which the page tier cannot serve at level 0.
     *
     * @return the example
     */
    public static Map<String, Object> brownoutHysteresis() {
        Workload w = Workload.standard().with(Map.of("us", 600.0), 60)
                .withSurges(List.of(new Workload.Surge("us", 15_000_000L, 40_000_000L, 2.0)));
        Map<String, Config> configs = new LinkedHashMap<>();
        Config off = Config.defaults();
        off.brownout = false;
        configs.put("no brownout", off);
        Config naive = Config.defaults();
        naive.hysteresis = false;
        configs.put("naive controller", naive);
        configs.put("hysteresis (the design)", Config.defaults());
        Map<String, Object> out = new LinkedHashMap<>();
        Config d = Config.defaults();
        out.put("workload", "us only, 600 pages/s for 60 s, twice that from 15 s to 40 s; page tier sized at 1.6x "
                + "normal load at level 0");
        PageService probe = new World(d, List.of("us")).pages();
        List<Object> levels = new ArrayList<>();
        for (int l = 0; l <= 3; l++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("level", l);
            m.put("cpuUnitsPerPage", r3(probe.pageCpu(l)));
            m.put("cpuLoadDuringSurge", r3(2.0 * probe.pageCpu(l) / probe.pageCpu(0) / w.headroom()));
            levels.add(m);
        }
        out.put("cpuByLevel", levels);
        out.put("thresholds", Map.of("up", "error rate > " + d.upErrorRate + " or p95 > " + d.upP95Fraction
                        + " x budget, " + d.upWindows + " windows in a row",
                "down", "error rate < " + d.downErrorRate + " and p95 < " + d.downP95Fraction + " x budget, "
                        + d.downWindows + " windows in a row, and the dwell since the last change",
                "dwell", (d.baseDwellMicros / 1_000_000) + " s, doubled after a flap (up within "
                        + (d.flapWindowMicros / 1_000_000) + " s of a down), at most "
                        + (d.maxDwellMicros / 1_000_000) + " s"));
        Map<String, Object> rows = new LinkedHashMap<>();
        configs.forEach((name, cfg) -> {
            ChaosSimulation.Result r = ChaosSimulation.run(name, cfg, w, List.of());
            List<ChaosSimulation.Second> sec = r.seconds().get("us");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("levelChanges", r.levelChanges());
            m.put("maxLevel", r.regions().get("us").maxLevel());
            m.put("failed", r.failed());
            m.put("successPct", r.successPct());
            m.put("successDuringSurgePct", window(sec, 15, 40, true));
            m.put("revenuePct", r.revenuePct());
            m.put("p99Ms", r.p99Ms());
            m.put("levelBySecond", sec.stream().map(ChaosSimulation.Second::level).toList());
            m.put("failedPctBySecond", sec.stream().map(s -> s.pages() == 0 ? 0.0
                    : Math.round(s.failed() * 1000.0 / s.pages()) / 10.0).toList());
            List<Object> changes = new ArrayList<>();
            for (BrownoutController.Change c : r.levelHistory().get("us")) {
                Map<String, Object> ch = new LinkedHashMap<>();
                ch.put("atS", c.atMicros() / 1_000_000);
                ch.put("from", c.from());
                ch.put("to", c.to());
                ch.put("reason", c.reason());
                ch.put("errorRate", r3(c.errorRate()));
                ch.put("p95Ms", ms(c.p95Micros()));
                ch.put("dwellS", c.dwellMicros() / 1_000_000);
                changes.add(ch);
            }
            m.put("changes", changes.size() > 12 ? changes.subList(0, 12) : changes);
            rows.put(name, m);
        });
        out.put("configurations", rows);
        return out;
    }

    // ------------------------------------------------------------------ 5. consistency

    /**
     * Stale price shown versus price charged, the staleness bound, and the inventory
     * oversell risk of an approximate "in stock".
     *
     * @return the example
     */
    public static Map<String, Object> consistency() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Object> price = new ArrayList<>();
        for (long newPrice : new long[] {2499, 1499}) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("case", newPrice > 1999 ? "price rises 1999 -> 2499 during a price-service outage"
                    : "price drops 1999 -> 1499 during a price-service outage");
            for (boolean revalidate : new boolean[] {true, false}) {
                Config cfg = Config.defaults();
                cfg.revalidateAtCheckout = revalidate;
                World w = World.eu(cfg);
                w.backends().setPrice("sku-42", 1999);
                w.render("eu", "sku-42", 1);
                w.fault(Fault.errors("eu", Dependency.PRICE, 10, 200, 1.0));
                w.advanceTo(60_000_000L);
                w.backends().setPrice("sku-42", newPrice);
                Page p = w.render("eu", "sku-42", 120);
                @SuppressWarnings("unchecked")
                long shown = ((Number) ((Map<String, Object>) p.components().get(Dependency.PRICE).value())
                        .get("amountMinor")).longValue();
                List<Object> steps = new ArrayList<>();
                steps.add(Map.of("atS", 120, "step", "page shows " + shown + ", X-Degraded "
                        + String.join(",", p.degradedParts())));
                w.advanceTo(130_000_000L);
                CheckoutService.Outcome o1 = w.checkout().checkout("eu", "sku-42", 1, shown, w.now());
                steps.add(Map.of("atS", 130, "step", "checkout with shown price " + shown, "result",
                        o1.result().name(), "chargedMinor", o1.chargedMinor()));
                long charged = o1.chargedMinor();
                if (o1.result() != CheckoutService.Result.CHARGED) {
                    w.advanceTo(210_000_000L);
                    CheckoutService.Outcome o2 = w.checkout().checkout("eu", "sku-42", 1, shown, w.now());
                    steps.add(Map.of("atS", 210, "step", "price service back; checkout with shown price " + shown,
                            "result", o2.result().name(), "livePriceMinor", o2.livePriceMinor()));
                    if (o2.result() == CheckoutService.Result.PRICE_CHANGED) {
                        CheckoutService.Outcome o3 = w.checkout().checkout("eu", "sku-42", 1, o2.livePriceMinor(),
                                w.now());
                        steps.add(Map.of("atS", 210, "step", "customer confirms " + o2.livePriceMinor(), "result",
                                o3.result().name(), "chargedMinor", o3.chargedMinor()));
                        charged = o3.chargedMinor();
                    }
                }
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("steps", steps);
                v.put("chargedMinor", charged);
                v.put("livePriceMinor", newPrice);
                v.put("errorMinor", charged - newPrice);
                row.put(revalidate ? "withRevalidation" : "withoutRevalidation (the bug)", v);
            }
            price.add(row);
        }
        out.put("stalePriceAtCheckout", price);

        List<Object> bound = new ArrayList<>();
        Config ok = Config.defaults();
        Config bug = Config.defaults();
        bug.refreshCacheOnFallback = true;
        World wOk = World.eu(ok);
        World wBug = World.eu(bug);
        for (World w : List.of(wOk, wBug)) {
            w.backends().setPrice("sku-42", 1999);
            w.render("eu", "sku-42", 1);
            w.fault(Fault.errors("eu", Dependency.PRICE, 10, 100_000, 1.0));
        }
        for (int s : new int[] {300, 540, 660, 900, 1200, 1500}) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("atS", s);
            for (World w : List.of(wOk, wBug)) {
                Page p = w.render("eu", "sku-42", s);
                Map<String, Object> v = new LinkedHashMap<>(component(p.components().get(Dependency.PRICE)));
                v.put("buyable", p.buyable());
                row.put(w == wOk ? "boundEnforced" : "timestampRewrittenOnFallback (the bug)", v);
            }
            bound.add(row);
        }
        out.put("staleBoundPriceS", ok.spec(Dependency.PRICE).staleBoundMicros() / 1_000_000);
        out.put("stalenessBound", bound);

        List<Object> oversell = new ArrayList<>();
        for (int refresh : new int[] {5, 30, 120}) {
            for (int threshold : new int[] {1, 10, 25}) {
                OversellSimulation.Result with = OversellSimulation.run(40, 10, 0.1, 120, refresh, threshold, true, 7);
                OversellSimulation.Result without = OversellSimulation.run(40, 10, 0.1, 120, refresh, threshold,
                        false, 7);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("cacheRefreshS", refresh);
                row.put("safeThreshold", threshold);
                row.put("inStockShownWhenSoldOut", without.inStockWhenGone());
                row.put("soldWithoutRecheck", without.sold());
                row.put("oversoldWithoutRecheck", without.oversold());
                row.put("refusedAtCheckoutWithRecheck", with.refused());
                row.put("oversoldWithRecheck", with.oversold());
                oversell.add(row);
            }
        }
        out.put("oversellWorkload", "one SKU, 40 units, 10 page views/s, 10% of orderable views buy one, 120 s; below the threshold the page says \"limited, confirmed at checkout\" and that order checks live stock");
        out.put("oversellRisk", oversell);
        return out;
    }

    // ------------------------------------------------------------------ 6. partitioning

    /**
     * Degrade per region or per shard, not globally: breaker scope, brownout scope, hot keys
     * and a region evacuation with and without spare capacity.
     *
     * @return the example
     */
    public static Map<String, Object> partitioning() {
        Map<String, Object> out = new LinkedHashMap<>();
        Workload w30 = Workload.standard().with(Workload.standard().rates(), 30);

        List<Fault> shardFault = List.of(Fault.slow("ap", Dependency.CATALOGUE, 2, 10, 25, 150),
                Fault.slow("ap", Dependency.INVENTORY, 2, 10, 25, 150));
        Map<String, Object> scope = new LinkedHashMap<>();
        for (Granularity g : Granularity.values()) {
            Config cfg = Config.defaults();
            cfg.breakerGranularity = g;
            long[] shardCalls = new long[2];
            long[] hit = new long[5]; // pages on shard 2 in the window, live catalogue, cached, snapshot, other shards
            long[] other = new long[2];
            long[] apCalls = new long[2];
            List<Long> lat = new ArrayList<>();
            PageService.CallObserver calls = (req, shard, o, start) -> {
                Dependency d = o.call().dependency();
                if (req.region().equals("ap") && d == Dependency.CATALOGUE && start >= 10_000_000L
                        && start < 25_000_000L) {
                    apCalls[0]++;
                    if (o.kind() != CallRunner.Kind.OK) {
                        apCalls[1]++;
                    }
                }
                if (req.region().equals("ap") && shard == 2 && start >= 10_000_000L && start < 25_000_000L
                        && (d == Dependency.CATALOGUE || d == Dependency.INVENTORY)) {
                    shardCalls[0]++;
                    if (o.kind() != CallRunner.Kind.OK) {
                        shardCalls[1]++;
                    }
                }
            };
            ChaosSimulation.PageObserver pages = (p, sent) -> {
                if (!p.region().equals("ap") || p.components().isEmpty()) {
                    return;
                }
                Component cat = p.components().get(Dependency.CATALOGUE);
                long started = sent - p.latencyMicros();
                if (p.shard() == 2 && started >= 10_000_000L && started < 25_000_000L) {
                    hit[0]++;
                    lat.add(p.latencyMicros());
                    if (cat.source() == Source.LIVE) {
                        hit[1]++;
                    } else if (cat.value() instanceof Map<?, ?> m && m.containsKey("fromStaticSnapshot")) {
                        hit[3]++;
                    } else {
                        hit[2]++;
                    }
                } else if (p.shard() != 2) {
                    other[0]++;
                    if (cat.source() == Source.LIVE) {
                        other[1]++;
                    }
                }
            };
            ChaosSimulation.Result r = ChaosSimulation.run(g.name(), cfg, w30, shardFault, pages, calls);
            long[] l = lat.stream().mapToLong(Long::longValue).sorted().toArray();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("breakerKey", new com.tutorials.degradation.core.BreakerRegistry(cfg, null)
                    .key(Dependency.CATALOGUE, "ap", 2));
            m.put("callsToSlowShard", shardCalls[0]);
            m.put("timedOutCallsToSlowShard", shardCalls[1]);
            m.put("apCatalogueCallsFailedPct", ChaosSimulationPct.pct(apCalls[1], apCalls[0]));
            m.put("shard2PagesP50Ms", l.length == 0 ? 0 : ms(l[Math.max(0, (int) Math.ceil(0.50 * l.length) - 1)]));
            m.put("shard2PagesP95Ms", l.length == 0 ? 0 : ms(l[Math.max(0, (int) Math.ceil(0.95 * l.length) - 1)]));
            m.put("shard2CatalogueLivePct", ChaosSimulationPct.pct(hit[1], hit[0]));
            m.put("shard2CatalogueFromCachePct", ChaosSimulationPct.pct(hit[2], hit[0]));
            m.put("shard2CatalogueFromSnapshotPct", ChaosSimulationPct.pct(hit[3], hit[0]));
            m.put("otherShardsCatalogueLivePct", ChaosSimulationPct.pct(other[1], other[0]));
            m.put("apRevenuePct", r.regions().get("ap").revenuePct());
            m.put("breakerOpens", r.breakerOpens());
            scope.put(g.name().toLowerCase(java.util.Locale.ROOT), m);
        }
        out.put("breakerScope", Map.of("fault", "ap, database shard 2: catalogue and inventory +150 ms from 10 s to "
                + "25 s (both time out); 30 s, standard rates", "results", scope));

        Workload surge = w30.withSurges(List.of(new Workload.Surge("us", 10_000_000L, 25_000_000L, 2.0)));
        Map<String, Object> bscope = new LinkedHashMap<>();
        for (boolean perRegion : new boolean[] {true, false}) {
            Config cfg = Config.defaults();
            cfg.brownoutPerRegion = perRegion;
            ChaosSimulation.Result r = ChaosSimulation.run(perRegion ? "per region" : "global", cfg, surge, List.of());
            Map<String, Object> m = new LinkedHashMap<>();
            r.regions().forEach((reg, rr) -> m.put(reg, Map.of("maxLevel", rr.maxLevel(), "revenuePct",
                    rr.revenuePct(), "failed", rr.failed())));
            m.put("totalRevenuePct", r.revenuePct());
            bscope.put(perRegion ? "per region" : "global", m);
        }
        out.put("brownoutScope", Map.of("event", "us traffic doubles from 10 s to 25 s", "results", bscope));

        Config cfg = Config.defaults();
        Rand.Zipf z = new Rand.Zipf(w30.skus(), w30.zipf());
        Map<String, Object> hot = new LinkedHashMap<>();
        hot.put("skus", w30.skus());
        hot.put("cacheEntriesPerRegion", cfg.cacheCapacity);
        hot.put("skusCachedPct", ChaosSimulationPct.pct(cfg.cacheCapacity, w30.skus()));
        hot.put("requestsCoveredPct", r3(z.shareOfTop(cfg.cacheCapacity) * 100));
        hot.put("lruHitPct", lruHitPct(cfg.cacheCapacity, z));
        hot.put("hottestSkuRequestPct", r3(z.shareOfTop(1) * 100));
        hot.put("hottestSkuShard", com.tutorials.degradation.core.Hashing.shard("sku-1", cfg.shards));
        int[] perShard = new int[cfg.shards];
        double[] share = new double[cfg.shards];
        for (int i = 0; i < 100; i++) {
            int s = com.tutorials.degradation.core.Hashing.shard("sku-" + (i + 1), cfg.shards);
            perShard[s]++;
            share[s] += z.shareOfTop(i + 1) - z.shareOfTop(i);
        }
        List<Object> shares = new ArrayList<>();
        for (int s = 0; s < cfg.shards; s++) {
            shares.add(r3(share[s] * 100));
        }
        hot.put("top100RequestPctByShard", shares);
        out.put("hotKeys", hot);

        Workload evac = w30.withEvacuations(List.of(new Workload.Evacuation("ap", 10_000_000L,
                Map.of("eu", 0.5, "us", 0.5))));
        Map<String, Object> ev = new LinkedHashMap<>();
        for (double headroom : new double[] {1.2, 1.6}) {
            ChaosSimulation.Result r = ChaosSimulation.run("headroom " + headroom, Config.defaults(),
                    evac.withHeadroom(headroom), List.of());
            Map<String, Object> m = new LinkedHashMap<>();
            for (String reg : List.of("eu", "us")) {
                ChaosSimulation.RegionResult rr = r.regions().get(reg);
                double load = (w30.rates().get(reg) + 0.5 * w30.rates().get("ap")) / w30.rates().get(reg) / headroom;
                m.put(reg, Map.of("cpuLoadAfterEvacuation", r3(load), "maxLevel", rr.maxLevel(), "revenuePct",
                        rr.revenuePct(), "failed", rr.failed()));
            }
            m.put("totalRevenuePct", r.revenuePct());
            m.put("failed", r.failed());
            ev.put("headroom " + headroom, m);
        }
        out.put("evacuation", Map.of("event", "ap is evacuated at 10 s: its users go half to eu, half to us",
                "results", ev));
        return out;
    }

    /**
     * The top SKUs' share is what a cache that knew the ranking would cover; an LRU only knows what
     * was asked for lately. Measures the real cache: 400,000 requests, after 400,000 to fill it.
     */
    private static double lruHitPct(int capacity, Rand.Zipf z) {
        StaleCache cache = new StaleCache(capacity);
        Rand rand = new Rand(42);
        int n = 400_000;
        long before = 0;
        for (int i = 0; i < 2 * n; i++) {
            if (i == n) {
                before = cache.hits();
            }
            String sku = "sku-" + (z.sample(rand.uniform()) + 1);
            cache.get(sku, i, Long.MAX_VALUE);
            cache.put(sku, "page", i);
        }
        return Math.round((cache.hits() - before) * 1000.0 / n) / 10.0;
    }

    /** Percent helper shared with the simulation's rounding. */
    static final class ChaosSimulationPct {
        private ChaosSimulationPct() {
        }

        static double pct(double part, double whole) {
            return whole == 0 ? 0.0 : Math.round(part / whole * 100_000.0) / 1000.0;
        }
    }

    // ------------------------------------------------------------------ 7. load test

    /** @return the load-test results (cached: they take a few seconds) */
    public static synchronized List<ChaosSimulation.Result> cachedResults() {
        if (loadResults == null) {
            loadResults = LoadSimulation.runAll();
        }
        return loadResults;
    }

    /**
     * The deterministic load test of the README.
     *
     * @return the example
     */
    public static Map<String, Object> loadTest() {
        Map<String, Object> out = new LinkedHashMap<>();
        Workload w = LoadSimulation.workload();
        out.put("workload", "eu 400, us 600, ap 200 page views/s for 60 s; us doubles from 30 s to 45 s; "
                + w.skus() + " SKUs, Zipf " + w.zipf() + "; page tier at " + w.headroom()
                + "x and database at " + w.dbHeadroom() + "x normal load");
        List<Object> chaos = new ArrayList<>();
        for (Fault f : LoadSimulation.chaos()) {
            chaos.add(f.describe());
        }
        out.put("chaos", chaos);
        List<Object> rows = new ArrayList<>();
        for (ChaosSimulation.Result r : cachedResults()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("configuration", r.name());
            m.put("pages", r.pages());
            m.put("successPct", r.successPct());
            m.put("fullPct", r.fullPct());
            m.put("degradedPct", r.degradedPct());
            m.put("failedPct", r3(100.0 - r.successPct()));
            m.put("revenuePct", r.revenuePct());
            m.put("p50Ms", r.p50Ms());
            m.put("p95Ms", r.p95Ms());
            m.put("p99Ms", r.p99Ms());
            m.put("levelChanges", r.levelChanges());
            m.put("breakerOpens", r.breakerOpens());
            m.put("shed", r.shed());
            m.put("staleServed", r.staleServed());
            Map<String, Object> regions = new LinkedHashMap<>();
            r.regions().forEach((reg, rr) -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("pages", rr.pages());
                x.put("successPct", ChaosSimulationPct.pct(rr.pages() - rr.failed(), rr.pages()));
                x.put("revenuePct", rr.revenuePct());
                x.put("p99Ms", rr.p99Ms());
                x.put("maxLevel", rr.maxLevel());
                regions.put(reg, x);
            });
            m.put("regions", regions);
            rows.add(m);
            if (r.name().equals("full design")) {
                Map<String, Object> timeline = new LinkedHashMap<>();
                r.seconds().forEach((reg, sec) -> {
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("levelBySecond", sec.stream().map(ChaosSimulation.Second::level).toList());
                    x.put("servedPctBySecond", sec.stream().map(q -> q.pages() == 0 ? 100.0
                            : Math.round((q.pages() - q.failed()) * 1000.0 / q.pages()) / 10.0).toList());
                    x.put("revenuePctBySecond", sec.stream().map(q -> Math.round(q.revenuePct() * 10) / 10.0)
                            .toList());
                    x.put("readOnlyBySecond", sec.stream().map(ChaosSimulation.Second::readOnly).toList());
                    timeline.put(reg, x);
                });
                out.put("fullDesignTimeline", timeline);
            }
        }
        out.put("results", rows);
        return out;
    }
}
