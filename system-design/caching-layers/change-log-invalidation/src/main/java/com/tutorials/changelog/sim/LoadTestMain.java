package com.tutorials.changelog.sim;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: the simulation table (the same numbers on every machine), then a short
 * run over real HTTP that checks correctness and only prints its speed.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadTestMain {

    private LoadTestMain() {
    }

    /**
     * Entry point. It ends with an exception, and so with status 1, when a check of the HTTP run fails.
     *
     * @param args optional: number of HTTP requests, 4,000 when missing
     * @throws Exception if the server cannot start or a request fails
     */
    public static void main(String[] args) throws Exception {
        System.out.print(table(Simulation.runAll()));
        HttpLoadRun.Result http = HttpLoadRun.run(8, args.length > 0 ? Integer.parseInt(args[0]) : 4_000);
        System.out.print(http.describe());
        http.requireOk();
    }

    /**
     * Formats simulation results.
     *
     * @param results the runs
     * @return a text table
     */
    public static String table(List<SimResult> results) {
        StringBuilder out = new StringBuilder(String.format(Locale.ROOT,
                "(a) Simulation: %,d requests/s for %d s, %.0f%% writes, %.1f%% of writes lose their app server after "
                        + "the commit,%n    log lag %d ms, %d cache nodes, %,d items%n", Simulation.RATE,
                Simulation.SECONDS, Simulation.WRITE_SHARE * 100, Simulation.CRASH_SHARE * 100,
                Simulation.LOG_LAG / 1_000, Simulation.NODES, Simulation.ITEMS));
        Boolean shown = null;
        for (SimResult r : results) {
            if (shown == null || shown != r.invalidatorStops()) {
                shown = r.invalidatorStops();
                out.append(String.format(Locale.ROOT, "%n  %s%n  %-24s%8s%12s%12s%9s%9s%9s%10s%11s%n",
                        shown ? "the invalidator is down from second " + Simulation.STOPS_AT + " to "
                                + Simulation.BACK_AT : "the invalidator runs all the time",
                        "who deletes", "hit %", "stale reads", "longest ms", "packets", "deletes", "useful%",
                        "DB rd/s", "stale left"));
            }
            out.append(String.format(Locale.ROOT, "  %-24s%8.1f%12d%12.1f%9d%9d%9.1f%10d%11d%n", r.strategy().label(),
                    r.hitPercent(), r.staleReads(), r.longestStaleMs(), r.packets(), r.deletes(), r.usefulPercent(),
                    r.dbReadsPerSecond(), r.staleKeysAtEnd()));
        }
        return out.append(System.lineSeparator()).toString();
    }
}
