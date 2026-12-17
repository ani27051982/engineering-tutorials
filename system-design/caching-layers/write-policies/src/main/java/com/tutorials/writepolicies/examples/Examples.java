package com.tutorials.writepolicies.examples;

import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.cache.HashRing;
import com.tutorials.writepolicies.db.LatencyModel;
import com.tutorials.writepolicies.http.Json;
import com.tutorials.writepolicies.policy.Operation;
import com.tutorials.writepolicies.policy.Outcome;
import com.tutorials.writepolicies.policy.Policy;
import com.tutorials.writepolicies.policy.Runner;
import com.tutorials.writepolicies.policy.Settings;
import com.tutorials.writepolicies.sim.Scheduler;
import com.tutorials.writepolicies.support.Hashing;
import com.tutorials.writepolicies.support.Zipf;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * The five worked examples. Each returns plain maps and lists, so the same output is
 * printed by {@code make examples} / {@code make run-all} and compared with
 * {@code tests/regression/golden/<name>.json} by the regression tests. Everything runs on
 * a virtual clock with fixed latencies and seeds: same output on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class Examples {

    private static final String K = "item-1";

    private Examples() {
    }

    /** @return example name to its scenario, in README order */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> m = new LinkedHashMap<>();
        m.put("policies_side_by_side", Examples::policiesSideBySide);
        m.put("cache_aside_race", Examples::cacheAsideRace);
        m.put("write_back", Examples::writeBack);
        m.put("write_through_failures", Examples::writeThroughFailures);
        m.put("partitioning", Examples::partitioning);
        return m;
    }

    /**
     * Prints every example as JSON.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        for (Map.Entry<String, Supplier<Object>> e : all().entrySet()) {
            System.out.println("== " + e.getKey());
            System.out.println(Json.write(e.getValue().get()));
        }
    }

    private static Map<String, Object> op(String what, Runner.Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        Outcome o = r.outcome();
        m.put("op", what);
        m.put("ok", o.ok());
        m.put("source", o.ok() ? o.source() : o.error());
        m.put("version", o.version());
        m.put("ms", World.ms(r.micros()));
        return m;
    }

    // ------------------------------------------------------------------ 1

    /**
     * Example 1: the same eight steps through every policy the service offers: what each
     * read and write costs, where it is served from, and when the database has the write.
     *
     * @return per policy, its steps and database counters
     */
    public static Object policiesSideBySide() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Policy p : Policy.served()) {
            Settings s = World.settings();
            s.ttlMicros = 10_000_000;
            World w = new World(p, s, 3, 1_000, 10);
            long t0 = w.clock.micros();
            List<Object> ops = new ArrayList<>();
            ops.add(op("read (cold)", w.read(K)));
            ops.add(op("read again", w.read(K)));
            Runner.Result wr = w.write(K, "v1");
            ops.add(op("write v1", wr));
            boolean dbAtAck = w.db.peek(K).version() == wr.outcome().version();
            ops.add(op("read after the write", w.read(K)));
            w.advanceAndPump(1_100);
            boolean dbAfter = w.db.peek(K).version() == wr.outcome().version();
            w.clock.set(t0 + 8_500_000);
            ops.add(op("read at 8.5 s (85% of the TTL)", w.read(K)));
            w.pump();
            w.clock.set(t0 + 10_500_000);
            ops.add(op("read at 10.5 s (past the TTL)", w.read(K)));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ops", ops);
            m.put("databaseHasTheWriteWhenAcked", dbAtAck);
            m.put("databaseHasTheWriteAfter1s", dbAfter);
            m.put("dbReads", w.db.reads());
            m.put("dbWriteCalls", w.db.writeCalls());
            m.put("refreshes", w.sys.stats().refreshes.get());
            m.put("staleReads", w.checker.staleReads());
            out.put(p.id(), m);
        }
        return out;
    }

    // ------------------------------------------------------------------ 2

    /**
     * Example 2: the cache-aside race and its fixes, the writer-writer race of set-after-
     * write, and a thundering herd on a cold key.
     *
     * @return the three scenarios
     */
    public static Object cacheAsideRace() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> readRace = new LinkedHashMap<>();
        for (Policy p : List.of(Policy.CACHE_ASIDE, Policy.CACHE_ASIDE_VERSIONED, Policy.CACHE_ASIDE_LEASES,
                Policy.READ_THROUGH)) {
            readRace.put(p.id(), readRace(p));
        }
        out.put("slowReaderVsWriter", readRace);
        Map<String, Object> writeRace = new LinkedHashMap<>();
        for (Policy p : List.of(Policy.CACHE_ASIDE_SET, Policy.CACHE_ASIDE)) {
            writeRace.put(p.id(), writerRace(p));
        }
        out.put("twoWriters", writeRace);
        Map<String, Object> herd = new LinkedHashMap<>();
        for (Policy p : List.of(Policy.CACHE_ASIDE, Policy.CACHE_ASIDE_LEASES, Policy.READ_THROUGH)) {
            herd.put(p.id(), herd(p, 20));
        }
        out.put("twentyReadersOfAColdKey", herd);
        return out;
    }

    /**
     * Reader: miss, read the database (v0); its response is slow. Meanwhile a writer commits
     * v1 and invalidates. Then the reader fills the cache.
     */
    private static Map<String, Object> readRace(Policy p) {
        World w = new World(p, World.settings(), 1, 1_000, 10);
        Operation reader = w.sys.read(K);
        List<String> timeline = new ArrayList<>();
        w.clock.advance(reader.step(w.clock.micros()));
        timeline.add("reader: cache miss");
        long slowResponse = reader.step(w.clock.micros());
        timeline.add("reader: reads the database, gets v0 (the response is slow)");
        Runner.Result wr = w.write(K, "v1");
        timeline.add("writer: commits v1 (version " + wr.outcome().version() + "), then "
                + switch (p.write()) {
                    case DELETE_AFTER_WRITE -> p.read() == Policy.ReadPath.ASIDE_LEASES
                            ? "deletes the key (cancels the reader's lease)" : "deletes the key";
                    default -> "leaves a tombstone with version " + wr.outcome().version();
                });
        w.clock.advance(slowResponse);
        while (!reader.done()) {
            w.clock.advance(reader.step(w.clock.micros()));
        }
        CacheNode.Entry cached = w.owner(K).peek(K);
        String fill = cached != null && !cached.tombstone() && cached.version() == 0
                ? "reader: puts v0 into the cache (accepted)" : "reader: tries to put v0 into the cache (refused)";
        timeline.add(fill);
        Runner.Result next = w.read(K);
        timeline.add("next reader gets version " + next.outcome().version() + " from " + next.outcome().source());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("timeline", timeline);
        m.put("cachedAfterRace", cached == null ? "nothing" : cached.tombstone()
                ? "tombstone v" + cached.version() : "value v" + cached.version());
        m.put("nextReadVersion", next.outcome().version());
        m.put("staleUntilTtl", next.outcome().version() < wr.outcome().version());
        m.put("fillsRefused", w.owner(K).staleSetsRejected());
        return m;
    }

    /** W1 commits v1 and stalls; W2 commits v2 and updates the cache; W1 updates the cache. */
    private static Map<String, Object> writerRace(Policy p) {
        World w = new World(p, World.settings(), 1, 1_000, 10);
        Operation w1 = w.sys.write(K, "v1");
        w.clock.advance(w1.step(w.clock.micros()));
        w1.step(w.clock.micros()); // commit v1, then a pause before the cache call
        Runner.Result w2 = w.write(K, "v2");
        while (!w1.done()) {
            w.clock.advance(w1.step(w.clock.micros()));
        }
        w.record(w1, 0);
        Runner.Result next = w.read(K);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("database", "v" + w.db.peek(K).version());
        CacheNode.Entry e = w.owner(K).peek(K);
        m.put("cacheAfterBothWrites", e == null ? "nothing" : "v" + e.version());
        m.put("nextReadVersion", next.outcome().version());
        m.put("stale", next.outcome().version() < w2.outcome().version());
        return m;
    }

    private static Map<String, Object> herd(Policy p, int readers) {
        World w = new World(p, World.settings(), 1, 1_000, 10);
        Scheduler sched = new Scheduler(w.clock);
        for (int i = 0; i < readers; i++) {
            sched.start(w.sys.read(K), i * 100L);
        }
        List<Operation> ops = sched.runAll();
        long max = 0;
        int fromCache = 0;
        for (Operation op : ops) {
            max = Math.max(max, sched.latency(op));
            if (op.outcome().source().startsWith("cache")) {
                fromCache++;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("databaseReads", w.db.reads());
        m.put("servedByWaitingForTheFirst", fromCache);
        m.put("waits", w.sys.stats().waits.get());
        m.put("slowestReaderMs", World.ms(max));
        return m;
    }

    // ------------------------------------------------------------------ 3

    /**
     * Example 3: write-back coalescing and batching, flush on eviction, ordering per key,
     * back-pressure, and a node crash with no durability, a write-ahead log and a replica.
     *
     * @return the five scenarios
     */
    public static Object writeBack() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> co = new LinkedHashMap<>();
        for (Policy p : List.of(Policy.WRITE_THROUGH, Policy.WRITE_BACK)) {
            co.put(p.id(), coalescing(p));
        }
        out.put("coalescingAndBatching", co);
        Map<String, Object> ev = new LinkedHashMap<>();
        for (boolean flush : new boolean[] {true, false}) {
            ev.put(flush ? "flushOnEviction" : "dropOnEviction", eviction(flush));
        }
        out.put("eviction", ev);
        out.put("orderingPerKey", ordering());
        Map<String, Object> bp = new LinkedHashMap<>();
        for (Settings.BackPressure mode : Settings.BackPressure.values()) {
            bp.put(mode.name(), backPressure(mode));
        }
        out.put("backPressure", bp);
        Map<String, Object> crash = new LinkedHashMap<>();
        for (Policy p : List.of(Policy.WRITE_BACK, Policy.WRITE_BACK_WAL, Policy.WRITE_BACK_REPLICATED)) {
            crash.put(p.id(), crash(p));
        }
        out.put("nodeCrash", crash);
        return out;
    }

    /** 1,000 writes in one second on 50 keys (Zipf 1.0). */
    private static Map<String, Object> coalescing(Policy p) {
        World w = new World(p, World.settings(), 1, 1_000, 50);
        Zipf zipf = new Zipf(50, 1.0, new Random(3));
        long t0 = w.clock.micros();
        List<Long> lat = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            w.clock.set(Math.max(w.clock.micros(), t0 + i * 1_000L));
            if (i % 5 == 0) {
                w.pump();
            }
            lat.add(w.write("item-" + zipf.next(), "w" + i).micros());
        }
        w.advanceAndPump(1_100);
        w.sys.flushAll();
        lat.sort(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("writes", 1_000);
        m.put("writeP50Ms", World.ms(lat.get(499)));
        m.put("dbWriteCalls", w.db.writeCalls());
        m.put("dbRowsWritten", w.db.rowsWritten());
        m.put("coalesced", w.owner(K).coalesced());
        m.put("rowsSavedPercent", Math.round(1000.0 * (1_000 - w.db.rowsWritten()) / 1_000) / 10.0);
        m.put("lostWrites", w.checker.lostWriteCount(w.db));
        return m;
    }

    /** One node holding 10 entries; 15 dirty keys. */
    private static Map<String, Object> eviction(boolean flushOnEviction) {
        Settings s = World.settings();
        s.flushOnEviction = flushOnEviction;
        World w = new World(Policy.WRITE_BACK, s, 1, 10, 15);
        for (int i = 1; i <= 15; i++) {
            w.write("item-" + i, "w" + i);
        }
        CacheNode node = w.owner(K);
        int evictedDirty = (int) node.dirtyEvictions();
        int stillReadable = 0;
        for (int i = 1; i <= 15; i++) {
            if (w.read("item-" + i).outcome().version() > 0) {
                stillReadable++;
            }
        }
        w.pump();
        w.sys.flushAll();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dirtyEntriesEvicted", evictedDirty);
        m.put("readsThatSawTheirWrite", stillReadable);
        m.put("dbRowsWritten", w.db.rowsWritten());
        m.put("lostWrites", w.checker.lostWriteCount(w.db));
        return m;
    }

    /** Two flushes of one key in flight; the older one lands last. */
    private static Map<String, Object> ordering() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String variant : List.of("unordered, unconditional DB", "one flush per key in flight",
                "unordered, conditional DB")) {
            Settings s = World.settings();
            s.orderedFlush = variant.startsWith("one");
            s.maxConcurrentFlushes = 2;
            World w = new World(Policy.WRITE_BACK, s, 1, 1_000, 10);
            w.db.setConditionalWrites(variant.endsWith("conditional DB") && !variant.contains("unconditional"));
            w.write(K, "v1");
            w.clock.advance(1_000_000);
            Operation a = w.sys.background(w.clock.micros()).get(0);
            long aCost = a.step(w.clock.micros()); // takes [item-1 v1]; a slow commit (aCost)
            w.write(K, "v2");
            w.clock.advance(1_000_000);
            boolean secondTookTheKey = false;
            for (Operation b : w.sys.background(w.clock.micros())) {
                while (!b.done()) {
                    w.clock.advance(b.step(w.clock.micros()));
                }
                secondTookTheKey |= b.outcome().version() > 0; // rows in flush B
            }
            w.clock.advance(aCost);
            a.step(w.clock.micros()); // flush A (v1) lands last
            w.advanceAndPump(1_100);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("secondFlushTookTheKey", secondTookTheKey);
            m.put("databaseEndsAt", "v" + w.db.peek(K).version());
            m.put("versionRegressions", w.db.stats().get("versionRegressions"));
            m.put("lostWrites", w.checker.lostWriteCount(w.db));
            out.put(variant, m);
        }
        return out;
    }

    /** One node, at most 100 dirty records; 150 writes arrive before any flush is due. */
    private static Map<String, Object> backPressure(Settings.BackPressure mode) {
        Settings s = World.settings();
        s.maxDirty = 100;
        s.flushBatch = 50;
        s.backPressure = mode;
        World w = new World(Policy.WRITE_BACK, s, 1, 1_000, 150);
        int accepted = 0;
        int refused = 0;
        long max = 0;
        for (int i = 1; i <= 150; i++) {
            Runner.Result r = w.write("item-" + i, "w" + i);
            if (r.outcome().ok()) {
                accepted++;
            } else if (r.outcome().backPressure()) {
                refused++;
            }
            max = Math.max(max, r.micros());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("accepted", accepted);
        m.put("refusedWith503", refused);
        m.put("inlineFlushes", w.sys.stats().inlineFlushes.get());
        m.put("slowestWriteMs", World.ms(max));
        m.put("dirtyAfter", w.sys.dirtyEntries());
        return m;
    }

    /** 3 nodes, 300 keys written once; cache-1 dies before its flush; detect; restart. */
    private static Map<String, Object> crash(Policy p) {
        World w = new World(p, World.settings(), 3, 1_000, 300);
        for (int i = 1; i <= 300; i++) {
            w.write("item-" + i, "w" + i);
        }
        CacheNode victim = w.sys.cluster().node("cache-1");
        int dirty = victim.dirtyCount();
        w.sys.crashNode("cache-1");
        long staleBefore = w.checker.staleReads();
        for (int i = 1; i <= 300; i++) {
            w.read("item-" + i);
        }
        long staleWindow = w.checker.staleReads() - staleBefore;
        Map<String, Object> detect = w.sys.detectFailure("cache-1", w.clock.micros());
        staleBefore = w.checker.staleReads();
        for (int i = 1; i <= 300; i++) {
            w.read("item-" + i);
        }
        long staleAfterDetect = w.checker.staleReads() - staleBefore;
        Map<String, Object> restart = w.sys.restartNode("cache-1", w.clock.micros());
        w.sys.flushAll();
        staleBefore = w.checker.staleReads();
        for (int i = 1; i <= 300; i++) {
            w.read("item-" + i);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dirtyOnTheCrashedNode", dirty);
        m.put("staleReadsBeforeDetection", staleWindow);
        m.put("replicaRowsWrittenAtDetection", detect.get("replicaRowsWritten"));
        m.put("staleReadsAfterDetection", staleAfterDetect);
        m.put("walRecordsReplayedAtRestart", restart.get("walRecordsReplayed"));
        m.put("staleReadsAfterRestart", w.checker.staleReads() - staleBefore);
        m.put("lostWrites", w.checker.lostWriteCount(w.db));
        return m;
    }

    // ------------------------------------------------------------------ 4

    /**
     * Example 4: write-through partial failures in both directions, and write-around that
     * relies on the TTL.
     *
     * @return the scenarios
     */
    public static Object writeThroughFailures() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> cacheFails = new LinkedHashMap<>();
        for (boolean repair : new boolean[] {false, true}) {
            Settings s = World.settings();
            s.ttlMicros = 30_000_000;
            s.repairFailedCacheUpdates = repair;
            World w = new World(Policy.WRITE_THROUGH, s, 1, 1_000, 10);
            w.read(K); // cache v0
            w.owner(K).failNext(1);
            Runner.Result wr = w.write(K, "v1");
            List<Object> reads = new ArrayList<>();
            reads.add(readAt(w, "right after the write"));
            w.advanceAndPump(1_000);
            reads.add(readAt(w, "1 s later"));
            w.clock.advance(30_000_000);
            reads.add(readAt(w, "after the 30 s TTL"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("write", op("write v1", wr));
            m.put("database", "v" + w.db.peek(K).version());
            m.put("reads", reads);
            m.put("invalidationsQueued", w.sys.stats().invalidationsQueued.get());
            m.put("invalidationsRepaired", w.sys.stats().invalidationsRepaired.get());
            m.put("staleReads", w.checker.staleReads());
            cacheFails.put(repair ? "withInvalidationRetry" : "ignoreTheCacheError", m);
        }
        out.put("databaseOkCacheFails", cacheFails);
        Map<String, Object> dbFails = new LinkedHashMap<>();
        for (Policy p : List.of(Policy.WRITE_THROUGH_CACHE_FIRST, Policy.WRITE_THROUGH)) {
            Settings s = World.settings();
            s.ttlMicros = 30_000_000;
            World w = new World(p, s, 1, 1_000, 10);
            w.read(K);
            w.db.failNextWrites(1);
            Runner.Result wr = w.write(K, "v1");
            List<Object> reads = new ArrayList<>();
            reads.add(readAt(w, "right after the failed write"));
            w.clock.advance(30_000_000);
            reads.add(readAt(w, "after the TTL"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("write", op("write v1", wr));
            m.put("database", "v" + w.db.peek(K).version());
            m.put("reads", reads);
            dbFails.put(p.id(), m);
        }
        out.put("cacheOkDatabaseFails", dbFails);
        Map<String, Object> around = new LinkedHashMap<>();
        for (Policy p : List.of(Policy.WRITE_AROUND_TTL_ONLY, Policy.READ_THROUGH)) {
            Settings s = World.settings();
            s.ttlMicros = 5_000_000;
            World w = new World(p, s, 1, 1_000, 10);
            w.read(K);
            w.write(K, "v1");
            List<Object> reads = new ArrayList<>();
            reads.add(readAt(w, "right after the write"));
            w.clock.advance(5_000_000);
            reads.add(readAt(w, "after the 5 s TTL"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("reads", reads);
            m.put("staleReads", w.checker.staleReads());
            around.put(p.id(), m);
        }
        out.put("writeAround", around);
        return out;
    }

    private static Map<String, Object> readAt(World w, String when) {
        Runner.Result r = w.read(K);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("when", when);
        m.put("value", r.outcome().value());
        m.put("source", r.outcome().source());
        return m;
    }

    // ------------------------------------------------------------------ 5

    /**
     * Example 5: partitioning the cache with consistent hashing: balance, keys moved by a
     * node loss, hot keys, what each policy does when a node is lost, and a node that
     * rejoins with entries that missed invalidations.
     *
     * @return the scenarios
     */
    public static Object partitioning() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> balance = new LinkedHashMap<>();
        for (int vnodes : new int[] {1, 10, 100}) {
            HashRing ring = new HashRing(vnodes);
            for (int i = 1; i <= 4; i++) {
                ring.add("cache-" + i);
            }
            Map<String, Integer> share = new TreeMap<>();
            for (int k = 1; k <= 10_000; k++) {
                share.merge(ring.owner("item-" + k), 1, Integer::sum);
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("keysPerNode", share);
            m.put("largestOverAverage", Math.round(100.0 * share.values().stream().mapToInt(i -> i).max()
                    .orElse(0) / 2_500.0) / 100.0);
            balance.put(vnodes + " vnodes", m);
        }
        out.put("balance10000Keys4Nodes", balance);

        HashRing ring = new HashRing(100);
        for (int i = 1; i <= 4; i++) {
            ring.add("cache-" + i);
        }
        Map<String, String> before = new TreeMap<>();
        for (int k = 1; k <= 10_000; k++) {
            before.put("item-" + k, ring.owner("item-" + k));
        }
        ring.remove("cache-2");
        int movedRing = 0;
        int movedMod = 0;
        int ownedByDead = 0;
        for (int k = 1; k <= 10_000; k++) {
            String key = "item-" + k;
            if (!before.get(key).equals(ring.owner(key))) {
                movedRing++;
            }
            if (before.get(key).equals("cache-2")) {
                ownedByDead++;
            }
            if (Hashing.bucket(key, 4) != Hashing.bucket(key, 3)) {
                movedMod++;
            }
        }
        Map<String, Object> loss = new LinkedHashMap<>();
        loss.put("keysOnTheLostNode", ownedByDead);
        loss.put("keysMovedByTheRing", movedRing);
        loss.put("keysMovedByHashModN", movedMod);
        out.put("loseCache2", loss);

        ring.add("cache-2");
        Zipf zipf = new Zipf(10_000, 1.1, new Random(5));
        Map<String, Integer> load = new TreeMap<>();
        int hottest = 0;
        for (int i = 0; i < 100_000; i++) {
            int rank = zipf.next();
            if (rank == 1) {
                hottest++;
            }
            load.merge(ring.owner("item-" + rank), 1, Integer::sum);
        }
        Map<String, Object> hot = new LinkedHashMap<>();
        hot.put("requests", 100_000);
        hot.put("requestsPerNode", load);
        hot.put("item1Owner", ring.owner(K));
        hot.put("item1Requests", hottest);
        hot.put("busiestNodeShare", Math.round(1000.0 * load.values().stream().mapToInt(i -> i).max().orElse(0)
                / 100_000) / 1000.0);
        out.put("hotKeysZipf11", hot);

        Map<String, Object> perPolicy = new LinkedHashMap<>();
        for (Policy p : List.of(Policy.CACHE_ASIDE, Policy.READ_THROUGH, Policy.WRITE_THROUGH, Policy.WRITE_BACK,
                Policy.WRITE_BACK_WAL, Policy.WRITE_BACK_REPLICATED)) {
            perPolicy.put(p.id(), nodeLoss(p));
        }
        out.put("nodeLossPerPolicy", perPolicy);

        Map<String, Object> rejoin = new LinkedHashMap<>();
        for (boolean keep : new boolean[] {true, false}) {
            rejoin.put(keep ? "rejoinWithOldEntries" : "rejoinEmpty", rejoin(keep));
        }
        out.put("nodeRejoins", rejoin);
        return out;
    }

    /** 3 nodes; 300 keys written once and read (cached); cache-1 crashes; reads before and after detection. */
    private static Map<String, Object> nodeLoss(Policy p) {
        World w = new World(p, World.settings(), 3, 1_000, 300);
        for (int i = 1; i <= 300; i++) {
            w.write("item-" + i, "w" + i);
            w.read("item-" + i);
        }
        int keysOnNode = 0;
        for (int i = 1; i <= 300; i++) {
            if (w.owner("item-" + i).id().equals("cache-1")) {
                keysOnNode++;
            }
        }
        w.sys.crashNode("cache-1");
        long dbReads = w.db.reads();
        long stale0 = w.checker.staleReads();
        for (int i = 1; i <= 300; i++) {
            w.read("item-" + i);
        }
        long staleWindow = w.checker.staleReads() - stale0;
        w.sys.detectFailure("cache-1", w.clock.micros());
        long stale1 = w.checker.staleReads();
        for (int i = 1; i <= 300; i++) {
            w.read("item-" + i);
        }
        long staleAfter = w.checker.staleReads() - stale1;
        long reloads = w.db.reads() - dbReads;
        w.sys.restartNode("cache-1", w.clock.micros());
        w.sys.flushAll();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("keysOnTheNode", keysOnNode);
        m.put("databaseReadsFor600Reads", reloads);
        m.put("staleReadsBeforeDetection", staleWindow);
        m.put("staleReadsAfterDetection", staleAfter);
        m.put("lostWrites", w.checker.lostWriteCount(w.db));
        return m;
    }

    /** cache-1 is cut off and removed; a write lands elsewhere; cache-1 comes back. */
    private static Map<String, Object> rejoin(boolean keepEntries) {
        World w = new World(Policy.CACHE_ASIDE, World.settings(), 3, 1_000, 300);
        String key = null;
        for (int i = 1; i <= 300 && key == null; i++) {
            if (w.owner("item-" + i).id().equals("cache-1")) {
                key = "item-" + i;
            }
        }
        w.read(key);
        w.sys.cluster().node("cache-1").pause();
        w.sys.detectFailure("cache-1", w.clock.micros());
        w.write(key, "v1");
        w.read(key);
        w.sys.restartNode("cache-1", w.clock.micros(), keepEntries, true);
        Runner.Result r = w.read(key);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("readAfterRejoin", r.outcome().value());
        m.put("source", r.outcome().source());
        m.put("stale", w.checker.staleReads() > 0);
        return m;
    }
}
