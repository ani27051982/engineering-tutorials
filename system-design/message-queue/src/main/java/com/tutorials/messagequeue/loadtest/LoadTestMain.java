package com.tutorials.messagequeue.loadtest;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: the deterministic replication simulation (same numbers on every
 * machine, also checked against {@code tests/regression/golden/load_test.json}), then a
 * short real HTTP run whose speed depends on the machine and is only printed.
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
        ReplicationSimulation.Workload w = ReplicationSimulation.Workload.standard();
        System.out.printf(Locale.ROOT, "(a) Deterministic simulation (virtual clock): %,.0f records/s for %d s, "
                        + "%d brokers, %d partitions, %d Zipf(%.1f) keys,%n    GC pauses %.1f/s per broker "
                        + "(%d-%d ms), broker %d crashes at %.1f s (detected after %d ms), "
                        + "empty replacement at %.1f s%n%n",
                w.ratePerSec(), w.durationMs() / 1000, w.brokers(), w.partitions(), w.keys(), w.zipfS(),
                w.pausesPerSec(), w.pauseMinMs(), w.pauseMaxMs(), w.crashBroker(), w.crashAtMs() / 1000.0,
                w.detectMs(), w.restartAtMs() / 1000.0);
        List<ReplicationSimulation.Result> results = ReplicationSimulation.runAll();
        System.out.printf(Locale.ROOT, "%-30s %10s %8s %6s %6s %8s %8s %8s %8s%n", "configuration", "records/s",
                "errors", "lost", "dups", "p50 ms", "p95 ms", "p99 ms", "ISR -");
        for (ReplicationSimulation.Result r : results) {
            System.out.printf(Locale.ROOT, "%-30s %10.1f %7.2f%% %6d %6d %8.2f %8.2f %8.2f %8d%n", r.config(),
                    r.throughputPerSec(), r.errorRate() * 100, r.lost(), r.duplicates(), r.p50Ms(), r.p95Ms(),
                    r.p99Ms(), r.isrShrinks());
        }
        System.out.println();
        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(b) Real HTTP run (machine-dependent): %d clients, %d requests "
                        + "(%d produce, %d fetch) in %.2f s%n    %.0f req/s, p50 %.2f ms, p95 %.2f ms, "
                        + "p99 %.2f ms, errors %d%n",
                clients, http.requests(), http.produced(), http.fetched(), http.seconds(), http.requestsPerSec(),
                http.p50Ms(), http.p95Ms(), http.p99Ms(), http.errors());
        if (!http.problems().isEmpty()) {
            http.problems().forEach(p -> System.out.println("FAIL: " + p));
            System.exit(1);
        }
        System.out.println("    correctness: OK (no errors, every produced record is in the log, "
                + "metrics counters match)");
    }
}
