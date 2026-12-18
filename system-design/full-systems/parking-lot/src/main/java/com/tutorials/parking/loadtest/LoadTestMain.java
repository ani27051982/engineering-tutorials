package com.tutorials.parking.loadtest;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code make load-test}: the deterministic morning rush and booking burst (virtual clock,
 * same numbers on every machine), then short runs against the real HTTP server that check
 * correctness. Exits 1 if a safe design breaks an invariant or an HTTP run finds a problem.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadTestMain {

    private LoadTestMain() {
    }

    /**
     * Entry point.
     *
     * @param args optional: number of HTTP runs (default 1), cars per round (default 520)
     * @throws Exception on failure
     */
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        int runs = args.length > 0 ? Integer.parseInt(args[0]) : 1;
        int cars = args.length > 1 ? Integer.parseInt(args[1]) : 520;
        long t0 = System.nanoTime();
        boolean ok = true;
        Map<String, Object> report = LoadSimulation.report();
        Map<String, Object> w = (Map<String, Object>) report.get("workload");
        System.out.println("Deterministic load test (virtual clock): morning rush, " + w.get("sites") + " sites, "
                + w.get("spots") + " spots, " + w.get("gates") + " gates, " + w.get("window"));
        System.out.println();
        System.out.printf(Locale.ROOT, "| %-27s | %6s | %5s | %5s | %7s | %6s | %7s | %7s | %7s | %5s | %7s | %7s | %6s | %6s |%n",
                "configuration", "cars", "full", "req/s", "errors", "double", "entry50", "entry95", "entry99", "exits",
                "exit50", "exit99", "tmouts", "2xchg");
        System.out.println("|" + "-".repeat(29) + ("|" + "-".repeat(8)) + ("|" + "-".repeat(7)).repeat(2) + "|"
                + "-".repeat(9) + "|" + "-".repeat(8) + ("|" + "-".repeat(9)).repeat(3) + "|" + "-".repeat(7)
                + ("|" + "-".repeat(9)).repeat(2) + ("|" + "-".repeat(8)).repeat(2) + "|");
        for (Map<String, Object> r : (List<Map<String, Object>>) report.get("results")) {
            System.out.printf(Locale.ROOT,
                    "| %-27s | %6d | %5d | %5.3f | %6.2f%% | %6d | %7.1f | %7.1f | %7.1f | %5d | %7.1f | %7.1f | %6d | %6d |%n",
                    r.get("config"), r.get("admitted"), r.get("turnedAwayFull"), r.get("throughputPerSecond"),
                    100 * (double) r.get("errorRate"), r.get("doubleAssignedSpots"), r.get("entryP50Ms"),
                    r.get("entryP95Ms"), r.get("entryP99Ms"), r.get("exits"), r.get("exitP50Ms"), r.get("exitP99Ms"),
                    r.get("paymentTimeouts"), r.get("doubleCharges"));
            boolean safe = !r.get("allocator").equals("naive") && !r.get("config").toString().contains("bug");
            if (safe && (((Number) r.get("doubleAssignedSpots")).longValue() != 0
                    || ((Number) r.get("doubleCharges")).longValue() != 0)) {
                System.out.println("FAIL: " + r.get("config") + " broke an invariant");
                ok = false;
            }
        }
        System.out.println("(times in ms; req/s is gate requests per second over the 3-hour window; double = "
                + "double-assigned spots; 2xchg = double charges)");
        System.out.println();
        Map<String, Object> burst = (Map<String, Object>) report.get("bookingBurst");
        System.out.println("Booking burst: " + burst.get("workload"));
        System.out.printf(Locale.ROOT, "| %6s | %-20s | %6s | %6s | %9s | %9s | %7s | %7s | %8s |%n", "rate/s", "design",
                "booked", "double", "conflicts", "lock p99", "p50 ms", "p99 ms", "achieved");
        System.out.println("|" + "-".repeat(8) + "|" + "-".repeat(22) + ("|" + "-".repeat(8)).repeat(2)
                + ("|" + "-".repeat(11)).repeat(2) + ("|" + "-".repeat(9)).repeat(2) + "|" + "-".repeat(10) + "|");
        for (Map<String, Object> r : (List<Map<String, Object>>) burst.get("results")) {
            System.out.printf(Locale.ROOT, "| %6d | %-20s | %6d | %6d | %9.2f | %9.1f | %7.1f | %7.1f | %8d |%n",
                    r.get("ratePerSecond"), r.get("allocator") + " / " + r.get("strategy"), r.get("booked"),
                    r.get("doubleAssignedSpots"), r.get("conflictsPerBooking"), r.get("lockWaitP99Ms"), r.get("p50Ms"),
                    r.get("p99Ms"), r.get("achievedPerSecond"));
            if (!r.get("allocator").equals("naive") && ((Number) r.get("doubleAssignedSpots")).longValue() != 0) {
                System.out.println("FAIL: " + r.get("allocator") + " double-assigned a spot");
                ok = false;
            }
        }
        System.out.println("(conflicts = lost compare-and-set races per booking; achieved = bookings per second)");
        System.out.printf(Locale.ROOT, "(%.1f s)%n%n", (System.nanoTime() - t0) / 1e9);
        System.out.println("Real HTTP run (timings depend on the machine; the checks do not):");
        for (int i = 1; i <= runs; i++) {
            HttpLoadRun.Result r = HttpLoadRun.run(cars, 2, 16);
            System.out.println("  run " + i + ": " + r.summary());
            r.problems().stream().limit(10).forEach(p -> System.out.println("    problem: " + p));
            ok &= r.problems().isEmpty();
        }
        System.out.printf(Locale.ROOT, "%s in %.1f s%n", ok ? "PASS" : "FAIL", (System.nanoTime() - t0) / 1e9);
        if (!ok) {
            System.exit(1);
        }
    }
}
