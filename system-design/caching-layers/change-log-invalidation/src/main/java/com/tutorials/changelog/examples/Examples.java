package com.tutorials.changelog.examples;

import com.tutorials.changelog.app.AppServer;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.cache.Delete;
import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.Snapshot;
import com.tutorials.changelog.http.Json;
import com.tutorials.changelog.invalidation.Invalidator;
import com.tutorials.changelog.invalidation.Invalidator.Overflow;
import com.tutorials.changelog.invalidation.Invalidator.SavePoint;
import com.tutorials.changelog.invalidation.LogLag;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.SimulatedCrash;
import com.tutorials.changelog.support.Zipf;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

/**
 * The five worked examples. Each returns plain maps and lists, runs on a virtual clock with fixed
 * seeds, and is compared with its golden file by the regression tests.
 *
 * @author Animesh Kumar Dubey
 */
public final class Examples {

    private static final long MS = 1_000;
    /** With two log partitions this item is not in the same one as p1. */
    private static final String OTHER_PARTITION = "p3";

    private Examples() {
    }

    /** @return every example by name, in README order */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> all = new LinkedHashMap<>();
        all.put("crash_at_every_step", Examples::crashAtEveryStep);
        all.put("batching", Examples::batching);
        all.put("downtime_and_replay", Examples::downtimeAndReplay);
        all.put("out_of_order", Examples::outOfOrder);
        all.put("node_down", Examples::nodeDown);
        return all;
    }

    /**
     * Prints every example as one JSON object per line.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        all().forEach((name, example) -> System.out.println(Json.write(map("example", name, "result",
                example.get()))));
    }

    /** Builds an ordered map from name, value, name, value, ... */
    static Map<String, Object> map(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], pairs[i + 1]);
        }
        return m;
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    // ---- 1. A crash at every step ------------------------------------------------------------

    /** @return what stays stale when an app server or the invalidator dies, for every position */
    static Map<String, Object> crashAtEveryStep() {
        return map("write", "item p1 moves from category shoes to bags and gets a new value: 3 cache keys are old",
                "appServerDies", map("deleteFromTheApp", appCrashes(true), "deleteFromTheLog", appCrashes(false)),
                "invalidatorDies", invalidatorCrashes());
    }

    private static List<Object> appCrashes(boolean fromTheApp) {
        List<Object> rows = new ArrayList<>();
        for (int n = 1; ; n++) {
            World w = new World(2, 2, CacheNode.Config.standard(), World.immediate());
            w.warm(4, "shoes", "bags");
            CrashPlan crash = CrashPlan.atStep(n);
            boolean died = false;
            try {
                w.app.write("p1", "bags", "v2", fromTheApp, crash);
            } catch (SimulatedCrash dead) {
                died = true;
            }
            boolean committed = "v2".equals(w.db.peek("item:p1").value());
            if (!fromTheApp) {
                w.settle();
            }
            w.readAll();
            rows.add(map("diesAfter", died ? crash.trace().get(n - 1) : "no crash", "committed", committed,
                    "staleKeys", w.staleKeys()));
            if (!died) {
                return rows;
            }
        }
    }

    private static Map<String, Object> invalidatorCrashes() {
        List<Object> rows = new ArrayList<>();
        long needed = 0;
        for (int n = 1; ; n++) {
            World w = new World(2, 2, CacheNode.Config.standard(), World.immediate());
            w.warm(4, "shoes", "bags");
            long before = w.cluster.stats().deletes();
            CrashPlan crash = CrashPlan.atStep(n);
            w.startInvalidator(crash);
            w.put("p1", "bags", "v2");
            w.put("p2", null, "v2");
            boolean died = w.settleOrCrash();
            List<String> whileDead = w.staleKeys();
            if (died) {
                w.startInvalidator(CrashPlan.none());
                w.settle();
            }
            long deletes = w.cluster.stats().deletes() - before;
            w.readAll();
            rows.add(map("diesAfter", died ? crash.trace().get(n - 1) : "no crash", "staleWhileDead",
                    whileDead.size(), "staleAfterReplay", w.staleKeys().size(), "deletesApplied", deletes));
            if (!died) {
                needed = deletes;
                break;
            }
        }
        return map("deletesNeeded", needed, "runs", rows);
    }

    // ---- 2. Batching ---------------------------------------------------------------------------

    /** @return packets and delay for several batch sizes and flush delays, at two write rates */
    static Map<String, Object> batching() {
        long[][] settings = {{1, 0}, {50, 1}, {50, 5}, {50, 20}, {50, 100}, {500, 100}, {500, 500}};
        Map<String, Object> out = map("setup", "4 cache nodes, 10,000 items (Zipf 0.9), 200 categories, "
                + "one round per millisecond, 2 s of writes, 2 keys per write");
        for (int rate : new int[] {1_000, 10_000}) {
            List<Object> rows = new ArrayList<>();
            for (long[] s : settings) {
                rows.add(batchingRun(rate, (int) s[0], s[1] * MS));
            }
            out.put("writesPerSecond" + rate, rows);
        }
        return out;
    }

    private static Map<String, Object> batchingRun(int writesPerSecond, int batchSize, long delay) {
        World w = new World(4, 4, CacheNode.Config.standard(),
                Invalidator.Config.standard().batching(batchSize, delay));
        Zipf items = new Zipf(10_000, 0.9, new Random(7));
        int perRound = writesPerSecond / 1_000;
        for (int round = 0; round < 2_000; round++) {
            for (int i = 0; i < perRound; i++) {
                int item = items.next();
                w.db.put("p" + item, "c" + item % 200, "v" + round);
            }
            w.clock.advance(MS);
            w.invalidator.pump(w.clock.micros());
        }
        w.settle();
        Invalidator.Stats s = w.invalidator.stats();
        return map("batchSize", batchSize, "flushDelayMs", delay / MS, "keysToDelete", s.keys(), "deletesSent",
                s.deletes(), "packets", s.packets(), "deletesPerPacket", round((double) s.deletes() / s.packets()),
                "meanDelayMs", round(w.invalidator.delays().mean() / MS), "longestDelayMs",
                round(w.invalidator.delays().max() / (double) MS));
    }

    // ---- 3. Downtime and replay ----------------------------------------------------------------

    /** @return catching up after a stop, both ways of saving the position, and a log cut too short */
    static Map<String, Object> downtimeAndReplay() {
        return map("fiveSecondsDown", fiveSecondsDown(), "positionSaved",
                map("afterTheAcknowledgement", crashEverywhere(SavePoint.AFTER_ACK), "beforeTheDeletesAreSent",
                        crashEverywhere(SavePoint.BEFORE_SEND)), "logRemovedDuringTheDowntime", truncatedLog());
    }

    private static Map<String, Object> fiveSecondsDown() {
        World w = new World(4, 2, CacheNode.Config.standard(), Invalidator.Config.standard().reading(5, 0));
        String[] categories = new String[20];
        for (int c = 0; c < categories.length; c++) {
            categories[c] = "c" + c;
        }
        w.warm(2_000, categories);
        Random random = new Random(11);
        List<Object> timeline = new ArrayList<>();
        w.invalidator = null;
        for (int ms = 1; ms <= 5_000; ms++) {
            write(w, random, ms);
            if (ms % 1_000 == 0) {
                timeline.add(map("downForMs", ms, "logRecordsWaiting", waiting(w), "staleKeys", w.staleKeys().size()));
            }
        }
        long backlog = waiting(w);
        w.startInvalidator(CrashPlan.none());
        int ms = 0;
        // Writes go on while the backlog is read: 5 records per partition and millisecond.
        do {
            write(w, random, 5_000 + ++ms);
            w.invalidator.pump(w.clock.micros());
        } while (w.invalidator.lag(w.clock.micros()).ageMicros() > 10 * MS);
        Invalidator.Stats s = w.invalidator.stats();
        w.settle();
        return map("writesPerSecond", 1_000, "replayRecordsPerSecond", 10_000, "timeline", timeline, "backlog",
                backlog, "caughtUpAfterMs", ms, "recordsReplayed", s.records(), "keysToDelete", s.keys(),
                "deletesSent", s.deletes(), "packets", s.packets(), "longestDelayMs",
                Math.round(w.invalidator.delays().max() / (double) MS), "staleKeysAfterCatchUp", w.staleKeys().size());
    }

    private static void write(World w, Random random, int ms) {
        w.db.put("p" + (1 + random.nextInt(2_000)), null, "w" + ms);
        w.clock.advance(MS);
    }

    private static long waiting(World w) {
        return LogLag.of(w.db, w.store.load().positions(), w.clock.micros()).records();
    }

    private static Map<String, Object> crashEverywhere(SavePoint point) {
        int runs = 0;
        int runsWithStaleKeys = 0;
        int mostStaleKeys = 0;
        long repeated = 0;
        while (true) {
            World w = new World(3, 2, CacheNode.Config.standard(), World.immediate().saving(0, point));
            w.warm(12, "shoes", "bags", "hats");
            CrashPlan crash = CrashPlan.atStep(runs + 1);
            w.startInvalidator(crash);
            long before = w.cluster.stats().deletes();
            for (int i = 1; i <= 12; i++) {
                w.put("p" + i, null, "v2");
            }
            if (!w.settleOrCrash()) {
                break;
            }
            runs++;
            w.startInvalidator(CrashPlan.none());
            w.settle();
            // 12 items and 3 categories: 15 deletes are enough when nothing goes wrong.
            repeated += Math.max(0, w.cluster.stats().deletes() - before - 15);
            int stale = w.staleKeys().size();
            runsWithStaleKeys += stale > 0 ? 1 : 0;
            mostStaleKeys = Math.max(mostStaleKeys, stale);
        }
        return map("crashPositions", runs, "runsThatLeaveStaleKeys", runsWithStaleKeys, "mostStaleKeysInOneRun",
                mostStaleKeys, "deletesRepeatedOverAllRuns", repeated);
    }

    private static Map<String, Object> truncatedLog() {
        World w = new World(3, 2, CacheNode.Config.standard(), World.immediate());
        w.warm(300, "shoes", "bags", "hats");
        w.invalidator = null;
        for (int i = 1; i <= 100; i++) {
            w.put("p" + i, null, "v2");
        }
        int stale = w.staleKeys().size();
        for (int p = 0; p < w.db.partitions(); p++) {
            w.db.log(p).truncateBefore(w.db.log(p).next());
        }
        w.startInvalidator(CrashPlan.none());
        w.settle();
        return map("cachedKeysBefore", 303, "staleKeysBefore", stale, "partitionsWithoutThePosition",
                w.invalidator.stats().truncations(), "nodesFlushed",
                w.cluster.nodes().stream().filter(n -> n.entries().isEmpty()).count(), "staleKeysAfter",
                w.staleKeys().size());
    }

    // ---- 4. Out of order -----------------------------------------------------------------------

    /** @return the races between fills and deletes, with the version rule and without it */
    static Map<String, Object> outOfOrder() {
        CacheNode.Config with = CacheNode.Config.standard();
        CacheNode.Config without = with.withoutVersions();
        return map("slowFill", map("versions", slowFill(with), "noVersions", slowFill(without)),
                "twoLogPartitions", map("versions", twoPartitions(with), "noVersions", twoPartitions(without)),
                "repeatedDelete", map("versions", repeatedDelete(with), "noVersions", repeatedDelete(without)),
                "fillAfterTheTombstoneIsGone", lateFill());
    }

    private static World oneNode(CacheNode.Config config) {
        World w = new World(1, 2, config, World.immediate());
        w.put("p1", "shoes", "v1");
        w.put(OTHER_PARTITION, "shoes", "v1");
        w.settle();
        return w;
    }

    private static Map<String, Object> slowFill(CacheNode.Config config) {
        World w = oneNode(config);
        CacheNode node = w.ownerOfItem("p1");
        Snapshot old = w.db.read("item:p1");
        Change change = w.put("p1", null, "v2");
        w.settle();
        boolean accepted = node.fill("item:p1", old.value(), old.version(), w.clock.micros());
        AppServer.Answer next = w.app.read("item:p1");
        return map("events", List.of("reader misses and reads v1 at version " + old.version()
                        + "; the answer is slow", "a writer commits v2 at version " + change.version(),
                        "the delete for version " + change.version() + " arrives",
                        "the reader's fill arrives: " + (accepted ? "accepted" : "refused")),
                "nextRead", next.value(), "from", next.source().name(), "staleKeys", w.staleKeys());
    }

    private static Map<String, Object> twoPartitions(CacheNode.Config config) {
        World w = oneNode(config);
        CacheNode node = w.ownerOfItem("p1");
        String key = CacheKeys.category("shoes");
        Change first = w.put("p1", null, "v2");
        Snapshot between = w.db.read(key);
        Change second = w.put(OTHER_PARTITION, null, "v2");
        node.delete(new Delete(key, second.version()), w.clock.micros());
        node.delete(new Delete(key, first.version()), w.clock.micros());
        boolean accepted = node.fill(key, between.value(), between.version(), w.clock.micros());
        return map("partitions", List.of(first.partition(), second.partition()), "events",
                List.of("p1 changes at version " + first.version(), "a reader reads the list at version "
                                + between.version(), OTHER_PARTITION + " changes at version " + second.version(),
                        "the delete for version " + second.version() + " arrives first, then the one for version "
                                + first.version(), "the reader's fill arrives: " + (accepted ? "accepted" : "refused")),
                "cached", String.valueOf(node.entries().containsKey(key) ? node.entries().get(key).value() : null),
                "database", w.db.peek(key).value(), "staleKeys", w.staleKeys());
    }

    private static Map<String, Object> repeatedDelete(CacheNode.Config config) {
        World w = oneNode(config);
        CacheNode node = w.ownerOfItem("p1");
        Delete delete = new Delete("item:p1", w.put("p1", null, "v2").version());
        node.delete(delete, w.clock.micros());
        w.app.read("item:p1");
        long reads = w.db.reads();
        CacheNode.DeleteResult again = node.delete(delete, w.clock.micros());
        AppServer.Answer next = w.app.read("item:p1");
        return map("secondDelete", again.name(), "nextReadFrom", next.source().name(), "extraDatabaseReads",
                w.db.reads() - reads);
    }

    private static Map<String, Object> lateFill() {
        World w = oneNode(CacheNode.Config.standard());
        CacheNode node = w.ownerOfItem("p1");
        Snapshot old = w.db.read("item:p1");
        w.put("p1", null, "v2");
        w.settle();
        w.clock.advance(11_000 * MS);
        boolean accepted = node.fill("item:p1", old.value(), old.version(), w.clock.micros());
        return map("tombstoneTtlMs", 10_000, "fillArrivesAfterMs", 11_000, "tombstonesLeft", node.tombstones(),
                "floor", node.floor(), "fillVersion", old.version(), "accepted", accepted);
    }

    // ---- 5. A cache node is away ----------------------------------------------------------------

    /** @return what happens to a node that was cut off, for several bounds and policies */
    static Map<String, Object> nodeDown() {
        CacheNode.Config gated = CacheNode.Config.standard();
        return map("setup", "3 cache nodes, 1,500 items, 30 categories; cache-2 is cut off while 600 random "
                        + "items change, then it comes back with its old memory",
                "hintsFit", nodeDownRun(gated, 1_000, Overflow.FLUSH_NODE),
                "boundPassedThenFlush", nodeDownRun(gated, 100, Overflow.FLUSH_NODE),
                "boundPassedThenTtl", nodeDownRun(gated, 100, Overflow.WAIT_FOR_TTL),
                "hintsFitButNoGate", nodeDownRun(gated.withoutGate(), 1_000, Overflow.FLUSH_NODE));
    }

    private static Map<String, Object> nodeDownRun(CacheNode.Config config, int maxHints, Overflow overflow) {
        World w = new World(3, 2, config, World.immediate().batching(50, 0).hinting(maxHints, overflow));
        String[] categories = new String[30];
        for (int c = 0; c < categories.length; c++) {
            categories[c] = "c" + c;
        }
        w.warm(1_500, categories);
        CacheNode node = w.cluster.node("cache-2");
        int before = node.entries().size();
        node.cut();
        Random random = new Random(5);
        for (int i = 0; i < 600; i++) {
            w.put("p" + (1 + random.nextInt(1_500)), null, "v2");
            w.clock.advance(MS);
            w.invalidator.pump(w.clock.micros());
        }
        long hints = w.invalidator.stats().hints();
        long backlog = w.invalidator.lag(w.clock.micros()).records();
        List<String> missed = w.staleKeys();
        node.heal();
        AppServer.Answer first = w.app.read(missed.get(0));
        boolean firstIsStale = !first.value().equals(w.db.peek(missed.get(0)).value());
        long packets = w.invalidator.stats().packets();
        w.settle();
        long hintPackets = w.invalidator.stats().packets() - packets;
        int kept = node.entries().size();
        int staleAfter = w.staleKeys().size();
        long misses = node.stats().misses();
        w.readAll();
        return map("entriesOnTheNode", before, "keysMissed", missed.size(), "hintsKept", hints,
                "logRecordsHeldUp", backlog, "firstReadAfterTheReturn", first.source().name(), "firstReadIsStale",
                firstIsStale, "packetsToCatchUp", hintPackets, "entriesLeft", kept, "staleKeysAfter", staleAfter,
                "databaseReadsToRefillTheNode", node.stats().misses() - misses);
    }
}
