package com.tutorials.controlplane.sim;

import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The capacity plan at 1x, 10x and 100x. Plain arithmetic on the size of the file, the number of
 * servers and the time between two rounds.
 *
 * @author Animesh Kumar Dubey
 */
public final class Capacity {

    private static final int REQUESTS_PER_SERVER = 1_000;
    private static final double INTERVAL_S = 5;
    /** What one relay can hand out, in Gbit/s: a third of a 10 Gbit/s network card. */
    private static final double RELAY_GBIT = 3;

    private Capacity() {
    }

    /** @return the plan, one column for each size */
    public static Map<String, Object> run() {
        List<Object> plans = new ArrayList<>();
        for (int x : new int[] {1, 10, 100}) {
            int customers = 10_000 * x;
            int servers = 200 * x;
            long file = new Layout(64, 128, customers, 64).fileSize();
            double perServer = file * 8 / INTERVAL_S / 1e6;
            double all = perServer * servers / 1e3;
            plans.add(map("level", x + "x", "customers", customers, "peak_requests_per_second",
                    servers * REQUESTS_PER_SERVER, "servers", servers, "file_megabytes", round(file / 1e6),
                    "mbit_per_second_per_server", round(perServer), "gbit_per_second_from_the_store", round(all),
                    "gbit_per_second_in_cells_of_1x",
                    round(new Layout(64, 128, 10_000, 64).fileSize() * 8 / INTERVAL_S * servers / 1e9),
                    "publisher_megabytes_per_second", round(file * Group.values().length / INTERVAL_S / 1e6),
                    "relays", (int) Math.ceil(all / RELAY_GBIT), "gigabytes_kept_in_the_store",
                    round(file * 5.0 * Group.values().length / 1e9)));
        }
        return map("interval_s", INTERVAL_S, "requests_per_second_per_server", REQUESTS_PER_SERVER, "relay_gbit",
                RELAY_GBIT, "plans", plans);
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
