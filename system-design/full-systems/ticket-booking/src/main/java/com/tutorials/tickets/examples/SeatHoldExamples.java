// Author: Animesh Kumar Dubey
package com.tutorials.tickets.examples;

import com.tutorials.tickets.contention.ContentionBench;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Worked example 2: five ways to hold seats, on the same contended workload, at a steady
 * rate and in an on-sale rush.
 *
 * @author Animesh Kumar Dubey
 */
final class SeatHoldExamples {

    private SeatHoldExamples() {
    }

    static Map<String, Object> run() {
        Map<String, Object> out = new LinkedHashMap<>();
        ContentionBench.Workload steady = ContentionBench.Workload.standard();
        steady.ratePerSec = 2_000;
        ContentionBench.Workload rush = ContentionBench.Workload.standard();
        out.put("workload", workload(rush));
        out.put("steady", table(steady));
        out.put("rush", table(rush));
        return out;
    }

    private static Map<String, Object> workload(ContentionBench.Workload w) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("seats", ContentionBench.seats(w));
        m.put("sections", w.sections);
        m.put("sectionZipf", w.zipf);
        m.put("durationSec", w.durationMicros / 1e6);
        m.put("steadyRatePerSec", 2_000);
        m.put("rushRatePerSec", w.ratePerSec);
        m.put("viewStalenessMs", w.viewStalenessMicros / 1000);
        m.put("buyerTries", 1 + w.retries);
        m.put("dbRoundTripMs", w.dbRttMicros / 1000.0);
        m.put("connectionPool", w.poolSize);
        m.put("lockTimeoutMs", w.lockTimeoutMicros / 1000);
        m.put("holdServiceRoundTripMs", w.memRttMicros / 1000.0);
        m.put("holdServiceCpuUs", w.memServiceMicros);
        return m;
    }

    private static List<Object> table(ContentionBench.Workload w) {
        List<Object> rows = new ArrayList<>();
        for (ContentionBench.Result r : ContentionBench.runAll(w)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("strategy", r.strategy());
            m.put("buyers", r.buyers());
            m.put("buyersServed", r.buyersServed());
            m.put("attempts", r.attempts());
            m.put("held", r.held());
            m.put("taken", r.taken());
            m.put("lateConflicts", r.lateConflicts());
            m.put("timeouts", r.timeouts());
            m.put("deadlocks", r.deadlocks());
            m.put("holdsPerSec", World.round(r.holdsPerSec(), 1));
            m.put("roundTrips", World.round(r.roundTrips(), 2));
            m.put("maxLockQueue", r.maxLockQueue());
            m.put("peakPoolWait", r.peakPoolWait());
            m.put("p50Ms", r.p50Ms());
            m.put("p95Ms", r.p95Ms());
            m.put("p99Ms", r.p99Ms());
            rows.add(m);
        }
        return rows;
    }
}
