package com.tutorials.controlplane.examples;

import static com.tutorials.controlplane.examples.Examples.claim;
import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.support.StepHook;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Example 4: sending only the changes against sending everything every time. The work on a quiet
 * day, in a storm and after an outage; what a lost message does; and how big the file may get.
 *
 * @author Animesh Kumar Dubey
 */
final class ConstantWork {

    private static final int SERVERS = 200;
    private static final int STORM = 10_000;
    private static final int ROUNDS = (int) (60_000 / World.ROUND_MS);
    /** What one control plane server can prepare and send. An assumption, not a measurement. */
    private static final int ENTRIES_PER_SECOND = 100_000;
    /** A customer slot. A message about one change would hardly be smaller, with its number and signature. */
    private static final int SLOT_BYTES = 128;
    private static final int LOST_ONE_IN = 100_000;

    private ConstantWork() {
    }

    static Map<String, Object> run() {
        Layout layout = Layout.standard();
        long[] few = oneRound(World.shop(10));
        long[] many = oneRound(World.shop(layout.customers()));
        claim(few[0] == layout.fileSize() && many[0] == few[0] && many[1] == few[1],
                "10 customers and 10,000 give the same bytes");
        int entries = World.shop(layout.customers()).entries();
        List<Object> minutes = new ArrayList<>();
        minutes.add(changesOnly("a quiet minute, 1 change", 1, 0));
        minutes.add(changesOnly("a storm of 10,000 changes", STORM, 0));
        minutes.add(changesOnly("all servers come back at once", 0, entries));
        minutes.add(fullFile("every minute, whatever happens", layout));
        return map("servers", SERVERS, "round_ms", World.ROUND_MS, "slots", layout.slots(),
                "file_bytes_10_customers", few[0], "file_bytes_10000_customers", many[0],
                "minutes", minutes,
                "changes_a_minute_with_the_same_bytes", (long) ROUNDS * layout.fileSize() / SLOT_BYTES,
                "lost", List.of(changesWithLoss(false), changesWithLoss(true), fullFileWithLoss()),
                "sizes", sizes(), "largest_file_for_1_pct_of_1_gbit_bytes", largestFile());
    }

    /** One real round. Returns the size of the file that a server reads, and all bytes that it reads. */
    private static long[] oneRound(Settings settings) {
        World w = new World(Layout.standard(), settings);
        w.publisher("publisher-1", StepHook.none()).cycle();
        World.Server s = w.server(w.agent("gateway-1", w.checks(Group.REST), w.disk(), null));
        s.agent.poll();
        return new long[] {s.agent.live().file().bytes().length, w.store.bytesRead()};
    }

    private static Map<String, Object> changesOnly(String when, int changes, int entriesPerSnapshot) {
        long perServer = changes + entriesPerSnapshot;
        long sent = perServer * SERVERS;
        long bytes = sent * SLOT_BYTES;
        return row("changes only", when, sent, bytes, perServer, units(perServer, bytes / SERVERS),
                units(sent, bytes), "control plane");
    }

    private static Map<String, Object> fullFile(String when, Layout layout) {
        long written = (long) ROUNDS * Group.values().length;
        return row("full file", when, written * layout.slots(), (long) ROUNDS * SERVERS * layout.fileSize(),
                (long) ROUNDS * layout.slots(), units((long) ROUNDS * layout.slots(),
                        (long) ROUNDS * layout.fileSize()),
                units(written * layout.slots(), written * layout.fileSize()), "object store");
    }

    private static Map<String, Object> row(String design, String when, long entries, long bytes, long perServer,
                                           long unitsPerServer, long units, String sender) {
        return map("design", design, "when", when, "entries_of_the_control_plane", entries,
                "seconds_of_work_for_the_control_plane", Math.round(100.0 * entries / ENTRIES_PER_SECOND) / 100.0,
                "bytes_to_the_servers", bytes, "sent_by", sender, "entries_per_server", perServer,
                "cpu_units_control_plane", units, "cpu_units_per_server", unitsPerServer);
    }

    /** One unit for each entry that is read or written, and one for each KiB that is hashed, signed or sent. */
    private static long units(long entries, long bytes) {
        return entries + bytes / 1024;
    }

    /**
     * Sends a storm of changes to all servers and loses a few messages. Then an hour goes by with one change a
     * minute. With numbered messages a server sees the gap at the next message and asks for everything.
     */
    private static Map<String, Object> changesWithLoss(boolean numbered) {
        Random random = new Random(4);
        int entries = Layout.standard().customers();
        int[] truth = new int[entries];
        int[][] servers = new int[SERVERS][entries];
        boolean[] gap = new boolean[SERVERS];
        int lost = 0;
        int snapshots = 0;
        int wrongAfterStorm = 0;
        for (int change = 1; change <= STORM + 60; change++) {
            int entry = random.nextInt(entries);
            truth[entry] = change;
            for (int s = 0; s < SERVERS; s++) {
                if (random.nextInt(LOST_ONE_IN) == 0) {
                    lost++;
                    gap[s] = numbered;
                } else if (gap[s]) {
                    servers[s] = truth.clone();
                    snapshots++;
                    gap[s] = false;
                } else {
                    servers[s][entry] = change;
                }
            }
            if (change == STORM) {
                wrongAfterStorm = wrong(truth, servers);
            }
        }
        return map("design", numbered ? "changes only, messages numbered" : "changes only", "messages",
                (long) (STORM + 60) * SERVERS, "lost", lost, "servers_wrong_after_the_storm", wrongAfterStorm,
                "servers_wrong_an_hour_later", wrong(truth, servers), "full_copies_on_request", snapshots);
    }

    private static int wrong(int[] truth, int[][] servers) {
        int n = 0;
        for (int[] server : servers) {
            n += Arrays.equals(truth, server) ? 0 : 1;
        }
        return n;
    }

    /** The same share of losses would not hit a single round here, so every server loses one on purpose. */
    private static Map<String, Object> fullFileWithLoss() {
        World w = new World(Layout.small(), World.shop(20));
        Publisher publisher = w.publisher("publisher-1", StepHook.none());
        publisher.cycle();
        List<Agent> agents = new ArrayList<>();
        for (int i = 0; i < SERVERS; i++) {
            agents.add(w.agent("gateway-" + i, w.checks(Group.REST), w.disk(), null));
            agents.get(i).start();
        }
        long version = w.commit(World.shop(21));
        publisher.cycle();
        w.store.damageReads(bytes -> {
            bytes[bytes.length / 2] ^= 1;
            return bytes;
        });
        agents.forEach(Agent::poll);
        long wrong = agents.stream().filter(a -> a.live().version() != version).count();
        w.store.damageReads(bytes -> bytes);
        agents.forEach(Agent::poll);
        long wrongLater = agents.stream().filter(a -> a.live().version() != version).count();
        claim(wrong == SERVERS && wrongLater == 0, "a lost round is repaired by the next one");
        return map("design", "full file, one round lost by every server", "messages", 2 * SERVERS, "lost", wrong,
                "servers_wrong_after_the_storm", wrong, "servers_wrong_an_hour_later", wrongLater,
                "full_copies_on_request", 0);
    }

    private static List<Object> sizes() {
        List<Object> rows = new ArrayList<>();
        for (int customers : new int[] {10_000, 100_000, 1_000_000}) {
            Layout layout = new Layout(64, 128, customers, 64);
            double mbit = layout.fileSize() * 8.0 / World.ROUND_MS / 1_000;
            rows.add(map("customers", customers, "file_bytes", layout.fileSize(), "mbit_per_second_per_server",
                    Math.round(mbit * 10) / 10.0, "gbit_per_second_for_200_servers",
                    Math.round(mbit * SERVERS / 10) / 100.0, "share_of_a_1_gbit_link_pct",
                    Examples.percent(mbit, 1_000), "gigabytes_a_day_to_each_disk",
                    Math.round(layout.fileSize() * 86_400_000.0 / World.ROUND_MS / 1e8) / 10.0));
        }
        return rows;
    }

    private static long largestFile() {
        return 1_000_000_000L / 100 / 8 * World.ROUND_MS / 1_000;
    }
}
