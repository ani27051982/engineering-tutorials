package com.tutorials.degradation.loadtest;

import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.sim.ChaosSimulation;
import java.util.List;

/**
 * {@code make load-test}: the deterministic chaos load test (virtual clock, same numbers on
 * every machine), then a short run against the real HTTP server that checks correctness.
 * Exits 1 if the design misses its targets or the HTTP run finds a problem.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadTestMain {

    /** The full design must serve at least this share of pages under the chaos schedule. */
    public static final double SUCCESS_TARGET = 99.9;
    /** ... and keep at least this share of the revenue-weighted page value. */
    public static final double REVENUE_TARGET = 88.0;

    private LoadTestMain() {
    }

    /**
     * Entry point.
     *
     * @param args optional: number of HTTP runs (default 1), pages per run (default 3000)
     * @throws Exception on failure
     */
    public static void main(String[] args) throws Exception {
        int runs = args.length > 0 ? Integer.parseInt(args[0]) : 1;
        int pages = args.length > 1 ? Integer.parseInt(args[1]) : 3_000;
        long t0 = System.nanoTime();
        System.out.println("Deterministic load test (virtual clock): " + LoadSimulation.workload().rates()
                + " page views/s for 60 s, us doubles from 30 s to 45 s");
        System.out.println("Chaos schedule:");
        for (Fault f : LoadSimulation.chaos()) {
            System.out.println("  " + f.describe());
        }
        System.out.println();
        System.out.printf("| %-26s | %7s | %7s | %7s | %7s | %8s | %7s | %7s | %7s | %6s | %6s |%n", "configuration",
                "pages", "served", "full", "degr.", "revenue", "p50 ms", "p95 ms", "p99 ms", "levels", "opens");
        System.out.println("|" + "-".repeat(28) + ("|" + "-".repeat(9)).repeat(4) + "|" + "-".repeat(10)
                + ("|" + "-".repeat(9)).repeat(3) + ("|" + "-".repeat(8)).repeat(2) + "|");
        ChaosSimulation.Result design = null;
        for (ChaosSimulation.Result r : LoadSimulation.runAll()) {
            System.out.printf("| %-26s | %7d | %6.2f%% | %6.2f%% | %6.2f%% | %7.2f%% | %7.1f | %7.1f | %7.1f | %6d | %6d |%n",
                    r.name(), r.pages(), r.successPct(), r.fullPct(), r.degradedPct(), r.revenuePct(), r.p50Ms(),
                    r.p95Ms(), r.p99Ms(), r.levelChanges(), r.breakerOpens());
            if (r.name().equals("full design")) {
                design = r;
            }
        }
        System.out.printf("(%.1f s)%n%n", (System.nanoTime() - t0) / 1e9);
        boolean ok = true;
        if (design == null || design.successPct() < SUCCESS_TARGET || design.revenuePct() < REVENUE_TARGET) {
            System.out.println("FAIL: the full design missed its targets (served >= " + SUCCESS_TARGET
                    + "%, revenue >= " + REVENUE_TARGET + "%)");
            ok = false;
        }
        System.out.println("Real HTTP run (timings depend on the machine; the checks do not):");
        for (int i = 1; i <= runs; i++) {
            HttpLoadRun.Result r = HttpLoadRun.run(pages, 16);
            System.out.println("  run " + i + ": " + r.summary());
            List<String> problems = r.problems();
            problems.stream().limit(10).forEach(p -> System.out.println("    problem: " + p));
            ok &= problems.isEmpty();
        }
        System.out.printf("%s in %.1f s%n", ok ? "PASS" : "FAIL", (System.nanoTime() - t0) / 1e9);
        if (!ok) {
            System.exit(1);
        }
    }
}
