package com.tutorials.architectures.sim;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: the deterministic simulation (same numbers on every machine, also
 * checked against {@code tests/regression/golden/load_test.json}), then a short real HTTP run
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
     * @param args optional: HTTP clients and requests (defaults 8 and 3000); "sim" alone skips HTTP
     * @throws Exception if the HTTP run cannot start
     */
    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        List<SimResult> results = Simulation.all();
        printTable(results);
        System.out.printf(Locale.ROOT, "    (simulated in %.1f s of wall time)%n%n", (System.nanoTime() - t0) / 1e9);
        if (args.length > 0 && args[0].equals("sim")) {
            return;
        }
        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 3000;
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
        System.out.println("(a) Deterministic simulation (virtual clock, real module code): 1,000 req/s, ramp to "
                + "6,000 req/s from 5 s to 15 s,");
        System.out.println("    peak until 25 s, then 1,000 req/s until 30 s; 80% product reads, 12% add to cart, 8% "
                + "checkouts; 200 SKUs (Zipf).");
        System.out.println("    Payment provider 80 ms (2 s timeout); in the slow scenario it takes about 2.5 s from "
                + "16 s to 22 s. Autoscaler: 60% CPU, 3 s to start.");
        String last = "";
        for (SimResult r : results) {
            if (!r.scenario().equals(last)) {
                last = r.scenario();
                System.out.printf(Locale.ROOT, "%n  scenario: %s%n", r.scenario());
                System.out.printf(Locale.ROOT, "  %-20s %7s %7s %7s %6s %7s %6s %6s %5s %5s %6s %5s %5s %4s %5s%n",
                        "architecture", "co p50", "co p95", "co p99", "ok %", "rd p99", "rd err", "blast%", "hops",
                        "cores", "core-s", "procs", "comp", "late", "cons");
            }
            System.out.printf(Locale.ROOT,
                    "  %-20s %7.1f %7.1f %7.1f %6.1f %7.1f %6d %6.1f %5.2f %5d %6.0f %5d %5d %4d %5s%n",
                    r.architecture(), r.checkoutP50(), r.checkoutP95(), r.checkoutP99(), r.successRate(),
                    r.readP99(), r.readFailed(), r.blastRadiusPct(), r.hopsPerCheckout(), r.peakAppCores(),
                    r.coreSeconds(), r.peakProcesses(), r.compensations(), r.lateConfirmed(),
                    r.consistent() ? "yes" : "NO");
        }
        System.out.println();
        System.out.println("    co = checkout, rd = product read, latencies in ms; ok % = confirmed / (checkouts - "
                + "declined); blast% = reads during the slow");
        System.out.println("    window that failed or took over 200 ms; cores = peak application cores (databases: 16 cores vs 18 "
                + "in the microservices); core-s = allocated");
        System.out.println("    core-seconds incl. databases; comp = checkouts that ran compensations; late = confirmed "
                + "after the customer saw an error;");
        System.out.println("    cons = the real databases agree (every confirmed order paid and its stock sold, "
                + "nothing else held).");
        System.out.println();
        for (SimResult r : results) {
            System.out.printf(Locale.ROOT, "    %-20s %-30s instances at the end: %s%n", r.architecture(),
                    r.scenario(), r.instances());
        }
    }
}
