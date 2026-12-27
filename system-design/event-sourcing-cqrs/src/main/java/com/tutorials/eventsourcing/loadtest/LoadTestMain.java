package com.tutorials.eventsourcing.loadtest;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: the deterministic command simulation (same numbers on every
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
     * @param args optional: HTTP clients (at most 8) and requests (defaults 8 and 4000)
     * @throws Exception if the HTTP run cannot start
     */
    public static void main(String[] args) throws Exception {
        CommandSimulation.Workload w = CommandSimulation.Workload.standard();
        System.out.printf(Locale.ROOT, "(a) Deterministic simulation (virtual clock): %,.0f commands/s for %d s over "
                        + "%,d accounts, Zipf(%.1f) skew, %.0f%% withdrawals;%n    append %d us + %d us/event per "
                        + "partition, load+decide %d us, up to %d attempts (backoff %d us doubling, jittered), "
                        + "snapshot every %d events%n%n",
                w.ratePerSec(), w.durationMs() / 1000, w.accounts(), w.zipfS(), w.withdrawShare() * 100,
                w.appendBaseMicros(), w.appendPerEventMicros(), w.loadMicros(), w.maxAttempts(),
                w.backoffBaseMicros(), w.snapshotEvery());
        List<CommandSimulation.Result> results = CommandSimulation.runAll();
        System.out.printf(Locale.ROOT, "%-32s %9s %9s %7s %8s %8s %8s %7s %8s %9s %9s%n", "configuration",
                "cmds/s", "conflicts", "failed", "p50 ms", "p95 ms", "p99 ms", "hot p.", "max lag",
                "stale p50", "stale p99");
        for (CommandSimulation.Result r : results) {
            System.out.printf(Locale.ROOT, "%-32s %9.1f %9d %6.2f%% %8.2f %8.2f %8.2f %6.0f%% %8d %7.1fms %7.1fms%n",
                    r.config(), r.throughputPerSec(), r.conflicts(), r.errorRate() * 100, r.p50Ms(), r.p95Ms(),
                    r.p99Ms(), r.hottestPartitionShare() * 100, r.maxLagEvents(), r.stalenessP50Ms(),
                    r.stalenessP99Ms());
        }
        System.out.println();
        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(b) Real HTTP run (machine-dependent): %d clients, %d requests "
                        + "(%d commands, %d read-your-writes queries) in %.2f s%n    %.0f req/s, p50 %.2f ms, "
                        + "p95 %.2f ms, p99 %.2f ms, errors %d%n",
                clients, http.requests(), http.commands(), http.queries(), http.seconds(), http.requestsPerSec(),
                http.p50Ms(), http.p95Ms(), http.p99Ms(), http.errors());
        if (!http.problems().isEmpty()) {
            http.problems().forEach(p -> System.out.println("FAIL: " + p));
            System.exit(1);
        }
        System.out.println("    correctness: OK (no errors, every balance in the read model equals the sum of the "
                + "client's commands, read-your-writes always saw its own write, metrics counters match)");
    }
}
