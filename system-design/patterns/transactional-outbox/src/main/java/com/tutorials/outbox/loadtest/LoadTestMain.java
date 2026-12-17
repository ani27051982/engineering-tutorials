package com.tutorials.outbox.loadtest;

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
     * @param args optional: HTTP clients and requests (defaults 8 and 4000)
     * @throws Exception if the HTTP run cannot start
     */
    public static void main(String[] args) throws Exception {
        OutboxSimulation.Workload w = OutboxSimulation.Workload.standard();
        System.out.printf(Locale.ROOT, "(a) Deterministic simulation (virtual clock): %,.0f writes/s for %d s on %,d "
                        + "orders (Zipf %.1f), %d partitions, claim batch %d, row lease %d ms, partition lease %d ms,%n"
                        + "    broker round trip %.0f ms. Faults: a relay crashes after publishing (3 s), another stalls "
                        + "2.5 s (6 s), broker down 7-8 s,%n    every 997th ack lost, 1 in 5,000 payloads too large, "
                        + "consumer batches reordered and every 50th redelivered.%n%n",
                w.ratePerSec(), w.durationMs() / 1000, w.aggregates(), w.zipfS(), w.partitions(), w.batchSize(),
                w.rowLeaseMs(), w.partitionLeaseMs(), w.publishBaseMs());
        List<OutboxSimulation.Result> results = OutboxSimulation.runAll();
        System.out.printf(Locale.ROOT, "%-28s %9s %8s %8s %8s %8s %6s %6s %5s %5s %9s %10s%n", "configuration",
                "events/s", "p50 ms", "p95 ms", "p99 ms", "backlog", "dup pub", "dup app", "lost", "order",
                "queries/s", "rows scan/s");
        for (OutboxSimulation.Result r : results) {
            System.out.printf(Locale.ROOT, "%-28s %9.0f %8.0f %8.0f %8.0f %8d %6d %6d %5d %5d %9.0f %10.0f%n",
                    r.config(), r.throughputPerSec(), r.p50Ms(), r.p95Ms(), r.p99Ms(), r.peakBacklog(),
                    r.duplicatesPublished(), r.duplicatesApplied(), r.lostEvents(), r.outOfOrder(),
                    r.pollQueriesPerSec(), r.rowsScannedPerSec());
        }
        System.out.println("    dup pub = duplicates the broker stored; dup app = effects applied twice by the inbox "
                + "consumer (must be 0);");
        System.out.println("    lost and order (out-of-order applies per key) must be 0. A consumer without an inbox "
                + "would have applied:");
        for (OutboxSimulation.Result r : results) {
            if (r.duplicatesPublished() > 0) {
                System.out.printf(Locale.ROOT, "      %-28s %d duplicates, %d dead-lettered, %d parked, "
                                + "%d fenced mark-sent%n", r.config(), r.naiveDuplicateApplies(), r.deadLettered(),
                        r.parked(), r.fencedRows());
            }
        }
        System.out.println();
        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(b) Real HTTP run (machine-dependent): %d clients, %d requests "
                        + "(%d creates, %d status changes, %d reads) in %.2f s%n    %.0f req/s, p50 %.2f ms, "
                        + "p95 %.2f ms, p99 %.2f ms, errors %d; all %d events applied downstream in %.2f s%n",
                clients, http.requests(), http.creates(), http.updates(), http.reads(), http.seconds(),
                http.requestsPerSec(), http.p50Ms(), http.p95Ms(), http.p99Ms(), http.errors(), http.events(),
                http.drainSeconds());
        if (!http.problems().isEmpty()) {
            http.problems().forEach(p -> System.out.println("FAIL: " + p));
            System.exit(1);
        }
        System.out.println("    correctness: OK (no errors, every event published and applied exactly once, "
                + "metrics agree)");
    }
}
