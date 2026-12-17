package com.tutorials.saga.loadtest;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: (a) the deterministic saga simulation (same numbers on every
 * machine, also checked against {@code tests/regression/golden/load_test.json}) and (b) a
 * short real HTTP run whose speed depends on the machine and is only printed. Exits with
 * status 1 if any correctness check fails.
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
        SagaSimulation.Workload w = SagaSimulation.Workload.standard();
        System.out.printf(Locale.ROOT, "(a) Deterministic simulation (virtual clock): %,.0f sagas/s for %d s, then "
                        + "drain; %d partitions on %d orchestrators;%n    bus drops 0.5%% and duplicates 1%% of "
                        + "deliveries, delay 0.3 ms + log-normal (median 2 ms), capped at 250 ms;%n    transient "
                        + "failures inventory 1%%, payment 2%%, shipping 3%%; 3%% of cards declined; shipping down "
                        + "8.0 s to 9.5 s;%n    %,d SKUs (Zipf %.1f, hottest %,d units); orch-2 crashes at %d s and "
                        + "comes back at %d s%n%n",
                w.ratePerSec(), w.durationMs() / 1000, w.partitions(), w.instances(), w.skus(), w.zipf(),
                w.hotStock(), w.crashAtMs() / 1000, w.restartAtMs() / 1000);
        long t0 = System.nanoTime();
        List<SagaSimulation.Result> results = SagaSimulation.runAll();
        double simSeconds = (System.nanoTime() - t0) / 1e9;
        System.out.printf(Locale.ROOT, "%-26s %7s %9s %11s %6s %6s %8s %8s %8s %6s %8s %9s%n", "configuration",
                "sagas", "completed", "compensated", "stuck", "incons", "p50 ms", "p95 ms", "p99 ms", "msgs",
                "resumed", "takeover");
        boolean bad = false;
        for (SagaSimulation.Result r : results) {
            boolean choreography = r.config().startsWith("choreography");
            System.out.printf(Locale.ROOT, "%-26s %7d %9d %11d %6d %6d %8.1f %8.1f %8.1f %6.2f %8s %9s%n",
                    r.config(), r.sagas(), r.completed(), r.compensated(), r.stuck(), r.inconsistent(), r.p50Ms(),
                    r.p95Ms(), r.p99Ms(), r.messagesPerSaga(), choreography ? "n/a" : Long.toString(r.resumed()),
                    choreography ? "n/a" : String.format(Locale.ROOT, "%.2f s", r.takeoverMs() / 1000.0));
            if (!r.config().contains("no dedupe") && r.inconsistent() != 0) {
                bad = true;
            }
        }
        SagaSimulation.Result base = results.get(0);
        System.out.printf(Locale.ROOT, "    %s: %,d step retries, %,d timeouts, %,d duplicates answered from the "
                        + "inbox, %,d replies lost while a partition had no owner;%n    partitions per instance "
                        + "%s before the crash, %s after, %s after the restart; %,d double charges, stock "
                        + "imbalance %d%n",
                base.config(), base.retries(), base.timeouts(), base.duplicatesSkipped(), base.orphanReplies(),
                base.partitionsBefore(), base.partitionsAfter(), base.partitionsRestored(), base.doubleCharges(),
                base.stockImbalance());
        SagaSimulation.Result nodedupe = results.get(results.size() - 1);
        System.out.printf(Locale.ROOT, "    %s: %,d double charges (the bug the dedupe prevents)%n"
                + "    simulation wall time %.1f s%n%n", nodedupe.config(), nodedupe.doubleCharges(), simSeconds);

        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(b) Real HTTP run (machine-dependent): %d clients, %d requests (%d new orders, "
                        + "%d client retries, %d reads) in %.2f s;%n    bus drops 1%% and duplicates 2%%, each "
                        + "participant fails 1%% of calls;%n    %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, "
                        + "errors %d; sagas completed %d, compensated %d, inconsistent %d%n",
                clients, http.requests(), http.orders(), http.retries(), http.reads(), http.seconds(),
                http.requestsPerSec(), http.p50Ms(), http.p95Ms(), http.p99Ms(), http.errors(), http.completed(),
                http.compensated(), http.inconsistent());
        if (bad) {
            System.out.println("FAIL: a configuration with dedupe on has inconsistent sagas");
        }
        if (!http.problems().isEmpty()) {
            http.problems().forEach(p -> System.out.println("FAIL: " + p));
        }
        if (bad || !http.problems().isEmpty()) {
            System.exit(1);
        }
        System.out.println("    correctness: OK (no errors, retries replayed the same saga, every saga ended, none "
                + "inconsistent, stock conserved, metrics counters match)");
    }
}
