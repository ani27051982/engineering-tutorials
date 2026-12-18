package com.tutorials.indexing.sim;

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
     * @param args optional: HTTP clients and requests (defaults 8 and 4000); "sim" alone skips HTTP
     * @throws Exception if the HTTP run cannot start
     */
    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        Simulation.Results results = Simulation.runAll();
        Simulation.print(results);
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
}
