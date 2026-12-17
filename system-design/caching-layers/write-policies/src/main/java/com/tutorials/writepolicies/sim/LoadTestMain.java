package com.tutorials.writepolicies.sim;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: the deterministic simulation (same numbers on every machine, also
 * checked against {@code tests/regression/golden/load_test.json}), then a short real HTTP
 * run whose speed depends on the machine and is only printed.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadTestMain {

    private LoadTestMain() {
    }

    /**
     * Entry point.
     *
     * @param args optional: HTTP clients and requests (defaults 8 and 4000); "sim" alone skips HTTP
     * @throws Exception if the HTTP run cannot start
     */
    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        List<SimResult> results = Simulation.runAll();
        printTable(results);
        System.out.printf(Locale.ROOT, "    (simulated in %.1f s of wall time)%n%n", (System.nanoTime() - t0) / 1e9);
        if (args.length > 0 && args[0].equals("sim")) {
            return;
        }
        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        HttpLoadRun.print(http);
        if (!http.problems().isEmpty()) {
            http.problems().forEach(p -> System.out.println("FAIL: " + p));
            System.exit(1);
        }
    }

    /**
     * Prints the simulation table.
     *
     * @param results the runs
     */
    public static void printTable(List<SimResult> results) {
        System.out.println("(a) Deterministic simulation (virtual clock): 5,000 requests/s for 10 s on 10,000 items, "
                + "4 cache nodes x 2,000 entries,");
        System.out.println("    TTL 3 s, cache round trip 0.25 ms, DB read 2 ms / write 4 ms (+-25%, 2% of calls 10x "
                + "slower), 0.1% of DB calls fail;");
        System.out.println("    cache-2 crashes at 6 s, leaves the ring at 6.5 s, restarts empty at 8 s.");
        String last = "";
        for (SimResult r : results) {
            if (!r.workload().equals(last)) {
                last = r.workload();
                System.out.printf(Locale.ROOT, "%n  workload %s%n", r.workload());
                System.out.printf(Locale.ROOT, "  %-22s %6s %6s %6s %7s %7s %7s %6s %8s %8s %7s %5s %5s %4s%n",
                        "policy", "rd p50", "rd p95", "rd p99", "wr p50", "wr p95", "wr p99", "hit %", "DB rd/s",
                        "DB wr/s", "rows/s", "stale", "lost", "err");
            }
            System.out.printf(Locale.ROOT,
                    "  %-22s %6.2f %6.2f %6.2f %7.2f %7.2f %7.2f %6.1f %8.0f %8.0f %7.0f %5d %5d %4d%n",
                    r.policy(), r.readP50(), r.readP95(), r.readP99(), r.writeP50(), r.writeP95(), r.writeP99(),
                    r.hitRatio() * 100, r.dbReadsPerSec(), r.dbWritesPerSec(), r.dbRowsPerSec(), r.staleReads(),
                    r.lostWrites(), r.errors() + r.rejected());
        }
        System.out.println();
        System.out.println("    latencies in ms; DB wr/s = write calls (a batch counts once), rows/s = rows changed;");
        System.out.println("    stale = reads older than an acknowledged write; lost = acknowledged writes the DB never "
                + "got (after the final flush).");
    }
}
