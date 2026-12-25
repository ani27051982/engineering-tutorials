package com.tutorials.controlplane.sim;

import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * One day of 200 data servers: a quiet night, a storm of 10,000 changes, an hour without control
 * plane with a restart of all servers in the middle, and one broken entry. The same day for four
 * ways of getting the settings.
 *
 * <p>This is a model and not the real code: 3.5 million files would take hours to check. It counts
 * entries, bytes and seconds. The control plane is a queue that handles a fixed number of entries
 * per second.
 *
 * @author Animesh Kumar Dubey
 */
public final class DaySimulation {

    private static final int SERVERS = 200;
    private static final int DAY_S = 86_400;
    private static final int REQUESTS_PER_SECOND = 2_000;
    /** One simulated request stands for this many. */
    private static final int SAMPLE = 100;
    private static final int ROUND_S = 5;
    /** Entries that the control plane can handle in a second. */
    private static final int CAPACITY = 100_000;
    // The plan of the day, in seconds after midnight.
    private static final int STORM_AT = 11 * 3_600;
    private static final int STORM_S = 10;
    private static final int STORM = 10_000;
    private static final int DOWN_AT = 14 * 3_600;
    private static final int BACK_AT = 15 * 3_600;
    private static final int RESTART_AT = DOWN_AT + 1_800;
    private static final int BAD_AT = 17 * 3_600;
    private static final int FIXED_AT = BAD_AT + 600;
    private static final double ORDERS = 0.3;
    /** A look-up needs the customer, the route and the switch. */
    private static final int ENTRIES_PER_QUESTION = 3;
    private static final int SLOT = 128;
    private static final double LOST = 1e-5;

    /** The ways to get the settings. */
    public enum Way {
        /** Ask the control plane while the customer waits. */
        ASK("ask on every request"),
        /** The control plane sends each change to each server, which keeps the settings in memory. */
        PUSH("push changes, memory only"),
        /** The same, and the server saves them on disk. */
        PUSH_DISK("push changes, copy on disk"),
        /** This lesson. */
        FILE("full file every 5 s, copy on disk");

        private final String label;

        Way(String label) {
            this.label = label;
        }
    }

    private final Way way;
    private final Random random = new Random(2026);
    private final int[] changes = new int[DAY_S];
    private final double[] readyAgain = new double[SERVERS];
    private int waited;
    private double worked;
    private double busiest;
    private double longestQueue;
    private double bytes;
    private final List<Double> spread = new ArrayList<>();
    private double worstInTheStorm;
    private double worstWithTheBadEntry;

    private DaySimulation(Way way) {
        this.way = way;
        // The same changes for every way. What operators want during the outage happens when it is over.
        for (int t = 0; t < DAY_S; t++) {
            boolean day = t >= 8 * 3_600 && t < 18 * 3_600;
            int n = random.nextDouble() < (day ? 10 : 1) / 60.0 ? 1 : 0;
            n += t >= STORM_AT && t < STORM_AT + STORM_S ? STORM / STORM_S : 0;
            boolean down = t >= DOWN_AT && t < BACK_AT;
            changes[down ? BACK_AT : t] += n;
            waited += down ? n : 0;
        }
        Arrays.fill(readyAgain, RESTART_AT);
    }

    /** @return the day for all four ways, as the golden file has it */
    public static Map<String, Object> run() {
        List<Object> rows = new ArrayList<>();
        for (Way way : Way.values()) {
            rows.add(new DaySimulation(way).play());
        }
        return map("config", map("servers", SERVERS, "requests_per_second", REQUESTS_PER_SECOND,
                "one_simulated_request_stands_for", SAMPLE, "slots", Layout.standard().slots(), "file_bytes",
                Layout.standard().fileSize(), "round_s", ROUND_S, "control_plane_entries_per_second", CAPACITY,
                "storm_changes", STORM, "storm_s", STORM_S, "outage_minutes", (BACK_AT - DOWN_AT) / 60,
                "bad_entry_minutes", (FIXED_AT - BAD_AT) / 60), "rows", rows);
    }

    private Map<String, Object> play() {
        switch (way) {
            case ASK -> ask();
            case FILE -> file();
            default -> push();
        }
        long[] failed = new long[3];
        double[] latency = new double[DAY_S / SAMPLE * REQUESTS_PER_SECOND];
        int answered = 0;
        for (int t = 0; t < DAY_S; t++) {
            for (int i = 0; i < REQUESTS_PER_SECOND / SAMPLE; i++) {
                int server = random.nextInt(SERVERS);
                boolean order = random.nextDouble() < ORDERS;
                double ms = 21 * Math.exp(0.5 * random.nextGaussian());
                double question = 2 - Math.log(1 - random.nextDouble());
                if (way == Way.ASK && t >= DOWN_AT && t < BACK_AT || t >= RESTART_AT && t < readyAgain[server]) {
                    failed[0]++;
                } else if (way == Way.ASK && order && t >= BAD_AT && t < FIXED_AT) {
                    failed[1]++;
                } else {
                    latency[answered++] = way == Way.ASK ? ms + question : ms;
                }
            }
        }
        double[] sorted = Arrays.copyOf(latency, answered);
        Arrays.sort(sorted);
        spread.sort(null);
        return map("way", way.label, "requests", (long) DAY_S * REQUESTS_PER_SECOND, "failed", (failed[0] + failed[1])
                        * SAMPLE, "failed_in_the_outage", failed[0] * SAMPLE, "failed_by_the_bad_entry", failed[1]
                        * SAMPLE, "p50_ms", percentile(sorted, 0.5), "p95_ms", percentile(sorted, 0.95), "p99_ms",
                percentile(sorted, 0.99), "control_plane_entries_per_second_mean", Math.round(worked / DAY_S),
                "control_plane_entries_asked_for_in_the_busiest_second", Math.round(busiest),
                "longest_queue_s", round(longestQueue), "gigabytes_to_the_servers", round(bytes / 1e9),
                "change_everywhere_after_s_median", round(percentile(spread, 0.5)),
                "change_everywhere_after_s_worst_in_the_storm",
                round(worstInTheStorm), "change_everywhere_after_s_worst_with_the_bad_entry",
                round(worstWithTheBadEntry), "change_everywhere_after_s_worst",
                round(spread.isEmpty() ? 0 : spread.getLast()), "oldest_news_served_minutes", oldest(),
                "changes_that_waited", waited);
    }

    /** How long ago the settings behind an answer were heard of, at worst. */
    private long oldest() {
        return switch (way) {
            case ASK -> 0;
            case PUSH -> (RESTART_AT - DOWN_AT) / 60;
            default -> (BACK_AT - DOWN_AT) / 60;
        };
    }

    private void ask() {
        double perSecond = (double) REQUESTS_PER_SECOND * ENTRIES_PER_QUESTION;
        for (int t = 0; t < DAY_S; t++) {
            if (t < DOWN_AT || t >= BACK_AT) {
                work(0, perSecond + changes[t]);
                bytes += perSecond * SLOT;
            }
        }
    }

    /** Adds work of one second to the queue and returns how much of it is left at the end of that second. */
    private double work(double queue, double entries) {
        worked += entries;
        busiest = Math.max(busiest, entries);
        double left = Math.max(0, queue + entries - CAPACITY);
        longestQueue = Math.max(longestQueue, left / CAPACITY);
        return left;
    }

    /** A change that was made at second t was in use on all servers after this many seconds. */
    private void everywhere(int t, double seconds) {
        spread.add(seconds);
        if (t >= STORM_AT && t < STORM_AT + STORM_S) {
            worstInTheStorm = Math.max(worstInTheStorm, seconds);
        }
        if (t >= BAD_AT && t < FIXED_AT) {
            worstWithTheBadEntry = Math.max(worstWithTheBadEntry, seconds);
        }
    }

    /**
     * One message for each change and server, numbered. A server that misses one notices it at the next one and
     * asks for all settings, as the servers do that come back with an empty memory.
     */
    private void push() {
        int all = Layout.standard().slots();
        double queue = 0;
        double[] missedSince = new double[SERVERS];
        Arrays.fill(missedSince, -1);
        for (int t = 0; t < DAY_S; t++) {
            if (t >= DOWN_AT && t < BACK_AT) {
                continue;
            }
            double entries = (double) changes[t] * SERVERS;
            if (t == BACK_AT && way == Way.PUSH) {
                for (int s = 0; s < SERVERS; s++) {
                    entries += all;
                    readyAgain[s] = t + entries / CAPACITY;
                }
            }
            for (int s = 0; s < SERVERS && changes[t] > 0; s++) {
                if (missedSince[s] >= 0) {
                    entries += all;
                    everywhere((int) missedSince[s], t + (queue + entries) / CAPACITY - missedSince[s]);
                    missedSince[s] = -1;
                }
                if (random.nextDouble() < LOST * changes[t]) {
                    missedSince[s] = t;
                }
            }
            bytes += entries * SLOT;
            // The last message about a change leaves when the queue in front of it is gone. Then one trip.
            for (int i = 0; i < changes[t]; i++) {
                everywhere(t, (queue + entries) / CAPACITY + 0.05);
            }
            queue = work(queue, entries);
        }
    }

    /** The publisher writes at 0, 5, 10 and so on. Each server reads every 4 to 6 seconds, whenever that is. */
    private void file() {
        double perRound = (double) Layout.standard().slots() * Group.values().length;
        double[] next = new double[SERVERS];
        for (int s = 0; s < SERVERS; s++) {
            next[s] = random.nextDouble() * ROUND_S;
        }
        List<int[]> open = new ArrayList<>();
        for (int t = 0; t < DAY_S; t++) {
            if (changes[t] > 0) {
                open.add(new int[] {t, changes[t]});
            }
            if (t % ROUND_S != 0 || t >= DOWN_AT && t < BACK_AT) {
                continue;
            }
            work(0, perRound);
            double last = 0;
            for (int s = 0; s < SERVERS; s++) {
                while (next[s] < t + 0.2) {
                    bytes += Layout.standard().fileSize();
                    next[s] += ROUND_S * (0.8 + 0.4 * random.nextDouble());
                }
                last = Math.max(last, next[s]);
            }
            // While the file has the broken entry in it, every server refuses it as a whole.
            if (t >= BAD_AT && t < FIXED_AT) {
                continue;
            }
            for (int[] change : open) {
                for (int i = 0; i < change[1]; i++) {
                    everywhere(change[0], last - change[0]);
                }
            }
            open.clear();
        }
    }

    private static double percentile(double[] sorted, double q) {
        return Math.round(sorted[(int) (sorted.length * q)] * 10) / 10.0;
    }

    private static double percentile(List<Double> sorted, double q) {
        return sorted.isEmpty() ? 0 : sorted.get((int) (sorted.size() * q));
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
