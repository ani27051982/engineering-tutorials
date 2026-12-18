package com.tutorials.kafka.sim;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: (a) the deterministic simulation table, then (b) a short real HTTP
 * run whose correctness is checked. Exits with status 1 if any check fails.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadTestMain {

    private LoadTestMain() {
    }

    /**
     * @param args optional: client threads, produce requests
     * @throws Exception if the HTTP service cannot start
     */
    public static void main(String[] args) throws Exception {
        Settings w = LoadSimulation.standard();
        System.out.printf(Locale.ROOT, "(a) Deterministic simulation (virtual clock): %,.0f records/s for %d s, then %d s"
                        + " to drain;%n    %d brokers, %d partitions, replication factor %d, min.insync.replicas %d,"
                        + " acks=all, idempotent producers (%d), max.in.flight 5;%n    %d consumers (cooperative"
                        + " sticky), %d us per record; %,d keys, Zipf %.1f;%n    broker 2 crashes at 5 s (noticed 0.5 s"
                        + " later), consumer c2 crashes at 7 s, broker 2 returns at 9 s, c2 is replaced at 11 s%n%n",
                w.ratePerSec, w.durationMicros / 1_000_000, w.drainMicros / 1_000_000, w.brokers, w.partitions,
                w.replicationFactor, w.minIsr, w.producers, w.consumers, w.processingMicros, w.keys, w.zipf);
        long t0 = System.nanoTime();
        List<Result> results = LoadSimulation.runAll();
        double simSeconds = (System.nanoTime() - t0) / 1e9;
        System.out.printf(Locale.ROOT, "%-18s %7s %5s %6s %8s %8s %8s %8s %8s %6s %6s %6s %8s %8s%n", "configuration",
                "acked", "lost", "dups", "prod p50", "prod p99", "e2e p50", "e2e p95", "e2e p99", "batch",
                "ratio", "broker", "max lag", "hot part");
        boolean bad = false;
        for (Result r : results) {
            System.out.printf(Locale.ROOT, "%-18s %7d %5d %6d %8.2f %8.2f %8.2f %8.2f %8.2f %6.2f %6.3f %6.3f %8d %8.3f%n",
                    r.config(), r.acked(), r.lost(), r.logDuplicates(), r.produceP50(), r.produceP99(), r.e2eP50(),
                    r.e2eP95(), r.e2eP99(), r.avgBatchRecords(), r.compressionRatio(), r.brokerUtilization(),
                    r.maxPartitionLag(), r.hottestPartitionShare());
            if (r.lost() != 0 || r.logDuplicates() != 0 || r.failed() != 0 || r.outOfOrder() != 0) {
                bad = true;
            }
        }
        Result base = results.get(1);
        System.out.printf(Locale.ROOT, "    %s: %,d requests, %,d retries, %d leader elections, %d ISR shrinks, %d"
                        + " rebalance rounds,%n    %d partitions moved, %.2f partition-seconds unconsumed (longest"
                        + " %.0f ms), %d records processed twice, out of key order %d%n"
                        + "    simulation wall time %.1f s%n%n",
                base.config(), base.requests(), base.retries(), base.leaderElections(), base.isrShrinks(),
                base.rebalanceRounds(), base.partitionsMoved(), base.pausedPartitionSec(), base.maxPartitionPauseMs(),
                base.duplicatesProcessed(), base.outOfOrder(), simSeconds);

        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 3000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(b) Real HTTP run (machine-dependent): %d clients (%d producing, %d consuming"
                        + " in one group), broker 2 crashed and restarted midway;%n    %,d produce requests (%,d records,"
                        + " acks=all), %,d polls, %,d commits in %.2f s: %.0f req/s, %.0f records/s;%n    produce p50"
                        + " %.2f ms, p95 %.2f ms, p99 %.2f ms; poll p99 %.2f ms; errors %d; consumed %,d (%,d"
                        + " redelivered after rebalances)%n",
                clients, Math.max(1, clients / 2), clients - Math.max(1, clients / 2), http.produceRequests(),
                http.records(), http.polls(), http.commits(), http.seconds(), http.requestsPerSec(),
                http.recordsPerSec(), http.produceP50Ms(), http.produceP95Ms(), http.produceP99Ms(), http.pollP99Ms(),
                http.errors(), http.consumed(), http.redelivered());
        if (bad) {
            System.out.println("FAIL: a configuration lost, duplicated, reordered or failed records");
        }
        http.problems().forEach(p -> System.out.println("FAIL: " + p));
        if (bad || !http.problems().isEmpty()) {
            System.exit(1);
        }
        System.out.println("    correctness: OK (no errors, every acknowledged record consumed, per-key order kept"
                + " in the log, lag 0 at the end, metrics match)");
    }
}
