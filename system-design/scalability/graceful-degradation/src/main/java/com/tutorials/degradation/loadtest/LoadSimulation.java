package com.tutorials.degradation.loadtest;

import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.Granularity;
import com.tutorials.degradation.core.RecsFallback;
import com.tutorials.degradation.model.Dependency;
import com.tutorials.degradation.sim.ChaosSimulation;
import com.tutorials.degradation.sim.Workload;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The deterministic load test: the standard workload (three regions, 1,200 page views a
 * second, 20,000 SKUs with Zipf 1.0 popularity) for 60 virtual seconds under a fixed chaos
 * schedule, run against five configurations of the page service.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadSimulation {

    private LoadSimulation() {
    }

    /** @return the chaos schedule: one fault after another, overlapping, in different regions */
    public static List<Fault> chaos() {
        List<Fault> f = new ArrayList<>();
        f.add(Fault.hang("eu", Dependency.RECOMMENDATIONS, 10, 25));
        f.add(Fault.slow(null, Dependency.REVIEWS, -1, 15, 30, 120));
        f.add(Fault.errors("us", Dependency.PRICE, 25, 40, 0.4));
        f.add(Fault.slow("ap", Dependency.CATALOGUE, 2, 40, 50, 150));
        f.add(Fault.slow("ap", Dependency.INVENTORY, 2, 40, 50, 150));
        f.add(Fault.errors("eu", Dependency.CART, 45, 55, 1.0));
        return f;
    }

    /** @return the standard workload with the us flash sale (twice the traffic, 30 s to 45 s) */
    public static Workload workload() {
        return Workload.standard().withSurges(List.of(new Workload.Surge("us", 30_000_000L, 45_000_000L, 2.0)));
    }

    /** @return configuration name to settings, in table order */
    public static Map<String, Config> configs() {
        Map<String, Config> m = new LinkedHashMap<>();
        m.put("all or nothing", Config.allOrNothing());
        Config b = Config.defaults();
        b.breakers = false;
        b.brownout = false;
        m.put("timeouts + fallbacks", b);
        m.put("full design", Config.defaults());
        Config d = Config.defaults();
        d.recsFallback = RecsFallback.DB_TOP_SELLERS;
        d.fallbackRespectsDeadline = false;
        m.put("full design, DB fallback", d);
        Config e = Config.defaults();
        e.breakerGranularity = Granularity.GLOBAL;
        e.brownoutPerRegion = false;
        m.put("full design, global scope", e);
        return m;
    }

    /** @return one result per configuration, in table order */
    public static List<ChaosSimulation.Result> runAll() {
        List<ChaosSimulation.Result> out = new ArrayList<>();
        configs().forEach((name, cfg) -> out.add(ChaosSimulation.run(name, cfg, workload(), chaos())));
        return out;
    }

    /**
     * Prints the table (handy while tuning).
     *
     * @param args unused
     */
    public static void main(String[] args) {
        long t0 = System.nanoTime();
        for (ChaosSimulation.Result r : runAll()) {
            System.out.printf("%-28s pages %6d ok %7.3f%% full %7.3f%% degr %7.3f%% rev %7.3f%% p50 %6.1f p95 %6.1f p99 %7.1f "
                            + "lvl %3d opens %4d shed %5d%n", r.name(), r.pages(), r.successPct(), r.fullPct(),
                    r.degradedPct(), r.revenuePct(), r.p50Ms(), r.p95Ms(), r.p99Ms(), r.levelChanges(),
                    r.breakerOpens(), r.shed());
            r.regions().forEach((k, v) -> System.out.println("    " + k + " " + v));
        }
        System.out.printf("%.1f s%n", (System.nanoTime() - t0) / 1e9);
    }
}
