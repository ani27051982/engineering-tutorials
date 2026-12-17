package com.tutorials.payments.loadtest;

import com.tutorials.payments.reconciliation.BreakReport;
import com.tutorials.payments.reconciliation.SettlementFeed;
import com.tutorials.payments.reconciliation.StreamingReconciler;
import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: (a) the deterministic checkout simulation (same numbers on every
 * machine, also checked against {@code tests/regression/golden/load_test.json}), (b) a
 * streaming reconciliation of two million settlement lines, and (c) a short real HTTP run
 * whose speed depends on the machine and is only printed.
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
        CheckoutSimulation.Workload w = CheckoutSimulation.Workload.standard();
        System.out.printf(Locale.ROOT, "(a) Deterministic simulation (virtual clock): %,.0f checkouts/s for %d s, "
                        + "%.0f%% for merchant %s, %,d other merchants;%n    psp_a (1.8%% + 0.20) degrades from %d s "
                        + "to %d s (30%% 503, 5%% lost, 10%% slow, 1.5 s median), psp_b (2.2%% + 0.20) healthy, "
                        + "timeout %d ms;%n    risk slow from %d s to %d s, budget %d ms, fallback approves up to "
                        + "%.2f; capture holds a merchant row %d us; %d shards, %d sub-accounts%n%n",
                w.ratePerSec(), w.durationMs() / 1000, w.hotShare() * 100, CheckoutSimulation.HOT, w.merchants(),
                w.degradeFromMs() / 1000, w.degradeToMs() / 1000, w.pspTimeoutMs(), w.riskSlowFromMs() / 1000,
                w.riskSlowToMs() / 1000, w.riskBudgetMs(), w.fallbackAllowMinor() / 100.0, w.ledgerHoldMicros(),
                w.shards(), w.subAccounts());
        List<CheckoutSimulation.Result> results = CheckoutSimulation.runAll();
        System.out.printf(Locale.ROOT, "%-27s %7s %8s %8s %8s %8s %7s %7s %8s %9s %7s%n", "configuration", "auth/s",
                "success", "p50 ms", "p95 ms", "p99 ms", "double", "imbal.", "hot p99", "unknown", "on A");
        for (CheckoutSimulation.Result r : results) {
            System.out.printf(Locale.ROOT, "%-27s %7.1f %7.2f%% %8.1f %8.1f %8.1f %7d %7d %6.1fms %4d/%-4d %6.1f%%%n",
                    r.config(), r.authPerSec(), r.successRate() * 100, r.p50Ms(), r.p95Ms(), r.p99Ms(),
                    r.doubleCharges(), r.ledgerImbalance(), r.hotLockWaitP99Ms(), r.resolvedBySweeper(),
                    r.unknownAfterRun(), r.pspAShare() * 100);
        }
        CheckoutSimulation.Result base = results.get(1);
        System.out.printf(Locale.ROOT, "    (hot p99: wait for the hot merchant's row lock; unknown: charged per the "
                        + "sweeper's status query / UNKNOWN when traffic stopped)%n    %s: %,d checkouts, %,d risk "
                        + "fallbacks, %,d reviews, %,d status queries, psp_a breaker opened %d times%n%n",
                base.config(), base.checkouts(), base.riskFallbacks(), base.riskReviews(), base.statusQueries(),
                base.breakerOpens());

        int lines = 2_000_000;
        SettlementFeed feed = SettlementFeed.standard(7, lines);
        long t0 = System.nanoTime();
        BreakReport report = StreamingReconciler.run(feed.ledger(), feed.report(), feed.cutoff(), 16, 4);
        double recSeconds = (System.nanoTime() - t0) / 1e9;
        System.out.printf(Locale.ROOT, "(b) Streaming reconciliation (deterministic counts, machine-dependent time "
                + "%.2f s):%n", recSeconds);
        for (String line : report.text().split("\n")) {
            System.out.println("    " + line);
        }
        System.out.println();

        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(c) Real HTTP run (machine-dependent): %d clients, %d requests "
                        + "(%d checkouts, %d client retries, %d reads) in %.2f s%n    %.0f req/s, p50 %.2f ms, "
                        + "p95 %.2f ms, p99 %.2f ms, errors %d%n",
                clients, http.requests(), http.checkouts(), http.retries(), http.reads(), http.seconds(),
                http.requestsPerSec(), http.p50Ms(), http.p95Ms(), http.p99Ms(), http.errors());
        if (!http.problems().isEmpty()) {
            http.problems().forEach(p -> System.out.println("FAIL: " + p));
            System.exit(1);
        }
        System.out.println("    correctness: OK (no errors, every order charged once and emailed once, retries "
                + "replayed, ledger balanced, hot merchant's books match, metrics counters match)");
    }
}
