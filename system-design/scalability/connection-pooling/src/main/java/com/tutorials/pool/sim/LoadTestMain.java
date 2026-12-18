// Author: Animesh Kumar Dubey
package com.tutorials.pool.sim;

import com.tutorials.pool.examples.Scenarios;
import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: (a) the deterministic load simulation on a virtual clock (same
 * numbers on every machine, also checked against {@code tests/regression/golden/load_test.json})
 * and (b) a short real HTTP run whose speed depends on the machine and is only printed.
 * Exits with status 1 if any correctness check fails.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadTestMain {

    private LoadTestMain() {
    }

    /**
     * Entry point.
     *
     * @param args optional: HTTP clients and requests (defaults 8 and 4000)
     * @throws Exception if the HTTP run cannot start
     */
    public static void main(String[] args) throws Exception {
        LoadSimulation.Workload w = LoadSimulation.Workload.standard();
        System.out.println("(a) Deterministic simulation (virtual clock):");
        long t0 = System.nanoTime();
        List<LoadSimulation.Result> results = LoadSimulation.runAll();
        double simSeconds = (System.nanoTime() - t0) / 1e9;
        Scenarios.header(w).forEach(l -> System.out.println("    " + l));
        boolean bad = false;
        for (LoadSimulation.Result r : results) {
            System.out.println("    " + Scenarios.row(r));
            if (r.config().startsWith("pool") && r.broken() > 0) {
                bad = true; // every pooled configuration retries once and flushes on a broken connection
            }
        }
        LoadSimulation.Result best = results.get(1);
        System.out.printf(Locale.ROOT, "    %s: acquire wait p99 %.2f ms; failures %s%n    simulation wall time "
                + "%.1f s%n%n", best.config(), best.waitP99Ms(), best.failures(), simSeconds);

        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(b) Real HTTP run (machine-dependent): %d clients, %d requests (%d writes, "
                        + "%d read-your-writes reads, %d of them from a replica, %d reports) in %.2f s;%n"
                        + "    %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d; pools opened %d "
                        + "connections%n",
                clients, http.requests(), http.writes(), http.reads(), http.replicaReads(), http.reports(),
                http.seconds(), http.requestsPerSec(), http.p50Ms(), http.p95Ms(), http.p99Ms(), http.errors(),
                http.created());
        if (bad) {
            System.out.println("FAIL: a pooled configuration returned a stale-connection error to a client");
        }
        http.problems().forEach(p -> System.out.println("FAIL: " + p));
        if (bad || !http.problems().isEmpty()) {
            System.exit(1);
        }
        System.out.println("    correctness: OK (no errors, every read saw its own write, /metrics matches the "
                + "client counts, no pool grew past its size, no acquire timeouts, no leaks)");
    }
}
