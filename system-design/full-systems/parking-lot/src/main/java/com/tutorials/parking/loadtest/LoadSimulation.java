package com.tutorials.parking.loadtest;

import com.tutorials.parking.sim.ContentionSimulation;
import com.tutorials.parking.sim.RushSimulation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The deterministic part of {@code make load-test}: the morning rush under each configuration,
 * same seed for all, so the rows differ only by design, and a booking burst against one garage
 * for each allocator and strategy. The same rows go into
 * {@code tests/regression/golden/load_test.json}.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadSimulation {

    /** Seed of the rush. */
    public static final long SEED = 18_140L;

    private LoadSimulation() {
    }

    /** @return one row per configuration */
    public static List<Map<String, Object>> runAll() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (RushSimulation.Config c : RushSimulation.standardConfigs()) {
            rows.add(RushSimulation.run(c, SEED));
        }
        return rows;
    }

    /** @return the golden-file view: the workload and the rows */
    public static Map<String, Object> report() {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> w = new LinkedHashMap<>();
        w.put("sites", 5);
        w.put("spots", 1_260);
        w.put("gates", "20 (3 entry lanes and 1 exit lane per site)");
        w.put("window", "06:30 to 09:30, arrivals peak at 08:00 (sd 40 min)");
        w.put("arrivals", "95% of capacity, plus 15% of spots taken by overnight cars (80% of them leave)");
        w.put("shortStays", "12% of arrivals stay about 45 minutes");
        w.put("network", "gate to service round trip lognormal, median 40 ms");
        w.put("database", "one operation lognormal, median 1 ms");
        w.put("payments", "provider median 250 ms, 2% time out before charging, 2% after; timeout 2 s");
        w.put("seed", SEED);
        m.put("workload", w);
        m.put("results", runAll());
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("workload", "one 360-bay garage, " + ContentionSimulation.BOOKINGS
                + " bookings arriving at the given rate (Poisson), database operation median 1 ms");
        b.put("results", ContentionSimulation.sweep(SEED));
        m.put("bookingBurst", b);
        return m;
    }
}
