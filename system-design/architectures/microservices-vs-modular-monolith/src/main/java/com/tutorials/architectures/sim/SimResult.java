package com.tutorials.architectures.sim;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What one simulated run measured. Latencies are in milliseconds.
 *
 * @param architecture        monolith, monolith + bulkhead or microservices
 * @param scenario            the traffic scenario
 * @param requests            requests sent
 * @param checkouts           checkouts attempted
 * @param confirmed           checkouts the customer saw confirmed
 * @param declined            checkouts declined by the card issuer (not counted as failures)
 * @param failed              checkouts that failed (errors, timeouts, refusals)
 * @param successRate         confirmed / (checkouts - declined)
 * @param checkoutP50         checkout latency p50 (every attempt, as the customer saw it)
 * @param checkoutP95         p95
 * @param checkoutP99         p99
 * @param reads               product page reads
 * @param readFailed          reads that failed or timed out
 * @param readP50             read latency p50
 * @param readP99             read latency p99
 * @param readsInSlowWindow   reads that arrived while the payment provider was slow
 * @param blastRadiusPct      share of those reads that failed or missed the 200 ms read SLO, in percent
 * @param cartFailed          add-to-cart calls that failed
 * @param hopsPerCheckout     network calls per checkout (0 in the monolith)
 * @param compensations       checkouts that ran at least one compensation
 * @param rpcRetries          RPC retries
 * @param rpcTimeouts         RPC attempts that timed out
 * @param refused             requests refused because a pool or a bulkhead was full
 * @param peakAppCores        most application cores allocated at once
 * @param dbCores             database cores (fixed)
 * @param coreSeconds         allocated core-seconds (app + database) over the run
 * @param busyCoreSeconds     core-seconds actually used by the application
 * @param peakProcesses       most processes at once (app instances + databases)
 * @param instances           application instances per unit at the end of the run (who scaled out)
 * @param peakMemoryGb        most application memory at once
 * @param peakDbConnections   most connections allocated on the busiest database
 * @param hotRowWaitP99       p99 wait for a stock row lock (the hottest SKUs dominate)
 * @param lateConfirmed       orders confirmed after the customer had already been told it failed
 * @param recoveredSagas      sagas the recovery job had to finish at the end
 * @param consistent          every confirmed order has a kept payment and sold stock, and nothing
 *                            else holds stock or money
 * @param timeline            one point per second: allocated app cores, % of reads that were bad,
 *                            % of checkouts that succeeded
 * @author Animesh Kumar Dubey
 */
public record SimResult(String architecture, String scenario, long requests, long checkouts, long confirmed,
                        long declined, long failed, double successRate, double checkoutP50, double checkoutP95,
                        double checkoutP99, long reads, long readFailed, double readP50, double readP99,
                        long readsInSlowWindow, double blastRadiusPct, long cartFailed, double hopsPerCheckout,
                        long compensations, long rpcRetries, long rpcTimeouts, long refused, int peakAppCores,
                        int dbCores, double coreSeconds, double busyCoreSeconds, int peakProcesses,
                        String instances, double peakMemoryGb, int peakDbConnections, double hotRowWaitP99, long lateConfirmed,
                        long recoveredSagas, boolean consistent, List<Point> timeline) {

    /**
     * One second of the run.
     *
     * @param second      the second
     * @param appCores    application cores allocated
     * @param readBadPct  reads that failed or missed 200 ms, in percent
     * @param checkoutOkPct checkouts that succeeded (declines excluded), in percent
     */
    public record Point(int second, int appCores, double readBadPct, double checkoutOkPct) {
    }

    /** @return the row as an ordered map for the golden file (the timeline is written separately) */
    public Map<String, Object> toGolden() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("architecture", architecture);
        m.put("scenario", scenario);
        m.put("requests", requests);
        m.put("checkouts", checkouts);
        m.put("confirmed", confirmed);
        m.put("declined", declined);
        m.put("failed", failed);
        m.put("success_rate_pct", successRate);
        m.put("checkout_p50_ms", checkoutP50);
        m.put("checkout_p95_ms", checkoutP95);
        m.put("checkout_p99_ms", checkoutP99);
        m.put("reads", reads);
        m.put("read_failed", readFailed);
        m.put("read_p50_ms", readP50);
        m.put("read_p99_ms", readP99);
        m.put("reads_in_slow_window", readsInSlowWindow);
        m.put("blast_radius_pct", blastRadiusPct);
        m.put("cart_failed", cartFailed);
        m.put("hops_per_checkout", hopsPerCheckout);
        m.put("compensations", compensations);
        m.put("rpc_retries", rpcRetries);
        m.put("rpc_timeouts", rpcTimeouts);
        m.put("refused", refused);
        m.put("peak_app_cores", peakAppCores);
        m.put("db_cores", dbCores);
        m.put("core_seconds", coreSeconds);
        m.put("busy_core_seconds", busyCoreSeconds);
        m.put("peak_processes", peakProcesses);
        m.put("instances", instances);
        m.put("peak_memory_gb", peakMemoryGb);
        m.put("peak_db_connections", peakDbConnections);
        m.put("hot_row_wait_p99_ms", hotRowWaitP99);
        m.put("late_confirmed", lateConfirmed);
        m.put("recovered_sagas", recoveredSagas);
        m.put("consistent", consistent);
        return m;
    }
}
