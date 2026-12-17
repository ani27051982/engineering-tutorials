package com.tutorials.ridesharing.loadtest;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: the deterministic city simulation (same numbers on every machine,
 * also checked against {@code tests/regression/golden/load_test.json}), then a short real
 * HTTP run whose speed depends on the machine and is only printed.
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
        CitySimulation.Workload w = CitySimulation.Workload.standard();
        System.out.printf(Locale.ROOT, "(a) Deterministic city simulation (virtual clock): %,d drivers pinging every "
                        + "%.0f s for %d s; %.0f requests/s until %d s, then %.0f/s;%n    a stadium spike of +%.0f "
                        + "requests/s from %d s to %d s; routing down %d-%d s; %.0f%% of phones go silent at %d s%n%n",
                w.drivers(), w.pingIntervalMs() / 1000.0, w.durationSec(), w.baseRatePerSec(), w.spikeEndSec(),
                w.lateRatePerSec(), w.spikeRatePerSec(), w.spikeStartSec(), w.spikeEndSec(), w.routerDownFromSec(),
                w.routerDownToSec(), w.silentShare() * 100, w.silentAtSec());
        List<CitySimulation.Run> runs = CitySimulation.runAll();
        System.out.printf(Locale.ROOT, "%-32s %8s %7s %8s %8s %8s %8s %8s %9s %9s %7s%n", "dispatch", "requests",
                "matched", "pickup", "p50 s", "p95 s", "p99 s", "wait p95", "re-offers", "conflicts", "double");
        for (CitySimulation.Run run : runs) {
            CitySimulation.Result r = run.result();
            System.out.printf(Locale.ROOT, "%-32s %8d %6.2f%% %7.1fs %8.0f %8.0f %8.0f %7.1fs %9d %9d %7d%n",
                    r.config(), r.requests(), r.matchRate() * 100, r.pickupMeanSec(), r.pickupP50Sec(),
                    r.pickupP95Sec(), r.pickupP99Sec(), r.waitP95Sec(), r.reoffers(), r.leaseConflicts(),
                    r.doubleAssignments());
        }
        CitySimulation.Run batched = runs.get(2);
        CitySimulation.Ingestion in = batched.ingestion();
        System.out.printf(Locale.ROOT, "%nLocation ingestion: %,d pings (%.0f/s), %,d coalesced, %,d stale or "
                        + "duplicate dropped, %d shed, %d silent drivers expired by the TTL%n    apply lag p50 %.0f ms, "
                        + "p99 %.0f ms, max %.0f ms (one partition stalled 10 s);%n    busiest partition %.1f%% of "
                        + "pings with hash placement, %.1f%% after splitting %s and moving %d cells%n",
                in.pingsReceived(), in.pingsPerSec(), in.coalesced(), in.stale(), in.shed(), in.expiredDrivers(),
                in.applyLagP50Ms(), in.applyLagP99Ms(), in.applyLagMaxMs(), in.busiestShareHashOnly() * 100,
                in.busiestShareAfterSplit() * 100, String.join(", ", in.splitCells()), in.movedCells());
        CitySimulation.Result br = batched.result();
        System.out.printf(Locale.ROOT, "ETA during the routing outage: %d stale-cache answers, %d straight-line "
                + "fallbacks, breaker opened %d times%n", br.etaStale(), br.etaFallbacks(), br.breakerOpens());
        CitySimulation.Surge s = batched.surge();
        System.out.printf(Locale.ROOT, "Surge in zone %s (batched 2 s run): raw %d changes / %d reversals, "
                        + "smoothed %d changes / %d reversals%n    raw      %s%n    smoothed %s%n%n",
                s.cell(), s.rawChanges(), s.rawReversals(), s.smoothedChanges(), s.smoothedReversals(),
                every(s.raw(), 6), every(s.smoothed(), 6));
        boolean simOk = runs.stream().skip(1).allMatch(r -> r.result().doubleAssignments() == 0);

        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(b) Real HTTP run (machine-dependent): %d clients, %d requests "
                        + "(%d pings, %d trips each retried once, %d completed) in %.2f s%n    %.0f req/s, p50 "
                        + "%.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d%n",
                clients, http.requests(), http.pings(), http.tripRequests(), http.completed(), http.seconds(),
                http.requestsPerSec(), http.p50Ms(), http.p95Ms(), http.p99Ms(), http.errors());
        if (!simOk) {
            System.out.println("FAIL: a configuration with conditional leases double-assigned a driver");
        }
        if (!http.problems().isEmpty()) {
            http.problems().forEach(p -> System.out.println("FAIL: " + p));
        }
        if (!simOk || !http.problems().isEmpty()) {
            System.exit(1);
        }
        System.out.println("    correctness: OK (no errors, every retry got its original trip back, no driver on "
                + "two active trips, metrics counters match)");
    }

    /** Every n-th sample (one per 30 s), as "x.yz" multipliers. */
    private static String every(List<Long> percents, int n) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < percents.size(); i += n) {
            out.append(String.format(Locale.ROOT, "%.1f ", percents.get(i) / 100.0));
        }
        return out.toString().trim();
    }
}
