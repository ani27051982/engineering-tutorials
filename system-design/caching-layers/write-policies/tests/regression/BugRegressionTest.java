package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.WritePoliciesService;
import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.LatencyModel;
import com.tutorials.writepolicies.examples.World;
import com.tutorials.writepolicies.metrics.Metrics;
import com.tutorials.writepolicies.policy.Operation;
import com.tutorials.writepolicies.policy.Outcome;
import com.tutorials.writepolicies.policy.Policy;
import com.tutorials.writepolicies.policy.Runner;
import com.tutorials.writepolicies.policy.Settings;
import com.tutorials.writepolicies.sim.Scheduler;
import com.tutorials.writepolicies.support.TimeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Every consistency bug the lesson talks about, reproduced step by step on a virtual clock,
 * each next to its fix. The test name says what goes wrong without the fix.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static final String K = "item-1";

    private static void finish(World w, Operation op) {
        while (!op.done()) {
            w.clock.advance(op.step(w.clock.micros()));
        }
    }

    /** Reader misses and reads v0 slowly; a writer commits v1 and invalidates; the reader fills. */
    private static Outcome slowReaderRace(Policy p) {
        World w = new World(p, World.settings(), 1, 1_000, 10);
        Operation reader = w.sys.read(K);
        long expected = w.checker.expectedAtLeast(K);
        w.clock.advance(reader.step(w.clock.micros())); // cache miss
        long slow = reader.step(w.clock.micros()); // database read returns v0, slowly
        w.write(K, "v1");
        w.clock.advance(slow);
        finish(w, reader);
        w.record(reader, expected);
        return w.read(K).outcome();
    }

    @Test
    void bugDeleteAfterWriteStillLosesToASlowReaderStaleSet() {
        assertEquals("v0", slowReaderRace(Policy.CACHE_ASIDE).value(), "the old value stays cached until the TTL");
        assertEquals("v1", slowReaderRace(Policy.CACHE_ASIDE_VERSIONED).value(), "fix: versioned set + tombstone");
        assertEquals("v1", slowReaderRace(Policy.CACHE_ASIDE_LEASES).value(), "fix: the delete cancels the lease");
        assertEquals("v1", slowReaderRace(Policy.READ_THROUGH).value(), "fix: the loader's fill is versioned");
    }

    private static String writerRace(Policy p) {
        World w = new World(p, World.settings(), 1, 1_000, 10);
        Operation w1 = w.sys.write(K, "v1");
        w.clock.advance(w1.step(w.clock.micros()));
        w1.step(w.clock.micros()); // v1 committed; W1 pauses before touching the cache
        w.write(K, "v2");
        finish(w, w1);
        return w.read(K).outcome().value();
    }

    @Test
    void bugSetAfterWriteLetsAnOlderWriterOverwriteTheCache() {
        assertEquals("v1", writerRace(Policy.CACHE_ASIDE_SET), "the database has v2, the cache v1");
        assertEquals("v2", writerRace(Policy.CACHE_ASIDE), "fix: delete instead of set");
    }

    private static long herdDatabaseReads(Policy p) {
        World w = new World(p, World.settings(), 1, 1_000, 10);
        Scheduler s = new Scheduler(w.clock);
        for (int i = 0; i < 20; i++) {
            s.start(w.sys.read(K), i * 100L);
        }
        s.runAll();
        return w.db.reads();
    }

    @Test
    void bugThunderingHerdWithoutLeasesReadsTheDatabaseOncePerReader() {
        assertEquals(20, herdDatabaseReads(Policy.CACHE_ASIDE));
        assertEquals(1, herdDatabaseReads(Policy.CACHE_ASIDE_LEASES), "fix: one lease, the others wait");
        assertEquals(1, herdDatabaseReads(Policy.READ_THROUGH), "fix: single-flight load");
    }

    private static long lostAfterEvictions(boolean flushOnEviction) {
        Settings s = World.settings();
        s.flushOnEviction = flushOnEviction;
        World w = new World(Policy.WRITE_BACK, s, 1, 10, 15);
        for (int i = 1; i <= 15; i++) {
            w.write("item-" + i, "w" + i);
        }
        w.sys.flushAll();
        return w.checker.lostWriteCount(w.db);
    }

    @Test
    void bugEvictingADirtyEntryWithoutFlushLosesTheWrite() {
        assertTrue(lostAfterEvictions(false) >= 5, "15 dirty writes into 10 slots");
        assertEquals(0, lostAfterEvictions(true), "fix: an evicted dirty entry is flushed first");
    }

    private static String twoFlushesInFlight(boolean ordered, boolean conditionalDb) {
        Settings s = World.settings();
        s.orderedFlush = ordered;
        s.maxConcurrentFlushes = 2;
        World w = new World(Policy.WRITE_BACK, s, 1, 1_000, 10);
        w.db.setConditionalWrites(conditionalDb);
        w.write(K, "v1");
        w.clock.advance(1_000_000);
        Operation a = w.sys.background(w.clock.micros()).get(0);
        long slowCommit = a.step(w.clock.micros()); // flush A takes v1; its commit is slow
        w.write(K, "v2");
        w.clock.advance(1_000_000);
        for (Operation b : w.sys.background(w.clock.micros())) {
            finish(w, b); // flush B (v2, if it may take the key) commits first
        }
        w.clock.advance(slowCommit);
        a.step(w.clock.micros()); // flush A (v1) lands last
        w.advanceAndPump(1_100);
        return w.db.peek(K).value();
    }

    @Test
    void bugTwoFlushesInFlightForOneKeyRegressTheDatabase() {
        assertEquals("v1", twoFlushesInFlight(false, false), "the older flush landed last and won");
        assertEquals("v2", twoFlushesInFlight(true, false), "fix: one flush per key in flight");
        assertEquals("v2", twoFlushesInFlight(false, true), "fix: the database ignores an older version");
    }

    private static long lostOnCrash(Policy p) {
        World w = new World(p, World.settings(), 3, 1_000, 300);
        for (int i = 1; i <= 300; i++) {
            w.write("item-" + i, "w" + i);
        }
        w.sys.crashNode("cache-1");
        w.sys.detectFailure("cache-1", w.clock.micros());
        w.sys.restartNode("cache-1", w.clock.micros());
        w.sys.flushAll();
        return w.checker.lostWriteCount(w.db);
    }

    @Test
    void bugWriteBackWithoutDurabilityLosesAckedWritesOnCrash() {
        assertTrue(lostOnCrash(Policy.WRITE_BACK) > 50, "every dirty record on cache-1 is gone");
        assertEquals(0, lostOnCrash(Policy.WRITE_BACK_WAL), "fix: the log is replayed at restart");
        assertEquals(0, lostOnCrash(Policy.WRITE_BACK_REPLICATED), "fix: the replica writes them at detection");
    }

    private static List<String> failedDatabaseWrite(Policy p) {
        World w = new World(p, World.settings(), 1, 1_000, 10);
        w.read(K);
        w.db.failNextWrites(1);
        boolean ok = w.write(K, "v1").outcome().ok();
        return List.of(String.valueOf(ok), w.read(K).outcome().value(), w.db.peek(K).value());
    }

    @Test
    void bugWriteThroughCacheFirstServesAValueTheDatabaseRejected() {
        assertEquals(List.of("false", "v1", "v0"), failedDatabaseWrite(Policy.WRITE_THROUGH_CACHE_FIRST),
                "the client was told the write failed, yet reads return it");
        assertEquals(List.of("false", "v0", "v0"), failedDatabaseWrite(Policy.WRITE_THROUGH),
                "fix: database first, cache second");
    }

    private static String readOneSecondAfterACacheFailure(boolean repair) {
        Settings s = World.settings();
        s.ttlMicros = 30_000_000;
        s.repairFailedCacheUpdates = repair;
        World w = new World(Policy.WRITE_THROUGH, s, 1, 1_000, 10);
        w.read(K);
        w.owner(K).failNext(1);
        assertTrue(w.write(K, "v1").outcome().ok(), "the database has it, so the write succeeds");
        w.advanceAndPump(1_000);
        return w.read(K).outcome().value();
    }

    @Test
    void bugWriteThroughIgnoringCacheFailureServesStaleUntilTtl() {
        assertEquals("v0", readOneSecondAfterACacheFailure(false));
        assertEquals("v1", readOneSecondAfterACacheFailure(true), "fix: queue the invalidation and retry it");
    }

    private static String readRightAfterWriteAround(Policy p) {
        World w = new World(p, World.settings(), 1, 1_000, 10);
        w.read(K);
        w.write(K, "v1");
        return w.read(K).outcome().value();
    }

    @Test
    void bugWriteAroundWithoutInvalidationServesStaleUntilTtl() {
        assertEquals("v0", readRightAfterWriteAround(Policy.WRITE_AROUND_TTL_ONLY));
        assertEquals("v1", readRightAfterWriteAround(Policy.READ_THROUGH), "fix: the write invalidates");
    }

    private static String readAfterRejoin(boolean keepEntries) {
        World w = new World(Policy.CACHE_ASIDE, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        w.read(key);
        w.sys.cluster().node("cache-1").pause(); // cut off, not dead: it keeps its entries
        w.sys.detectFailure("cache-1", w.clock.micros());
        w.write(key, "v1"); // the delete goes to the new owner
        w.sys.restartNode("cache-1", w.clock.micros(), keepEntries, true);
        return w.read(key).outcome().value();
    }

    @Test
    void bugRejoiningNodeServesEntriesThatMissedInvalidations() {
        assertEquals("v0", readAfterRejoin(true));
        assertEquals("v1", readAfterRejoin(false), "fix: a node rejoins the ring empty");
    }

    private static String readAfterHandBack(boolean drain) {
        World w = new World(Policy.WRITE_BACK, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        w.sys.crashNode("cache-1");
        w.sys.detectFailure("cache-1", w.clock.micros());
        Runner.Result wr = w.write(key, "v1"); // dirty on the node covering for cache-1
        assertTrue(wr.outcome().ok());
        w.sys.restartNode("cache-1", w.clock.micros(), false, drain);
        return w.read(key).outcome().value();
    }

    @Test
    void bugHandoffWithoutDrainServesOlderValue() {
        assertEquals("v0", readAfterHandBack(false), "cache-1 is back, empty, and the database never got v1");
        assertEquals("v1", readAfterHandBack(true), "fix: flush the covering node's dirty records first");
    }

    @Test
    void bugBackPressureOffWouldGrowTheBufferWithoutBound() {
        Settings s = World.settings();
        s.maxDirty = 50;
        World reject = new World(Policy.WRITE_BACK, s, 1, 1_000, 200);
        int refused = 0;
        for (int i = 1; i <= 150; i++) {
            if (reject.write("item-" + i, "x").outcome().backPressure()) {
                refused++;
            }
        }
        assertEquals(100, refused, "REJECT: the buffer stops at 50 and callers get 503");
        assertTrue(reject.sys.dirtyEntries() <= 50);
        s.backPressure = Settings.BackPressure.FLUSH_INLINE;
        World inline = new World(Policy.WRITE_BACK, s, 1, 1_000, 200);
        for (int i = 1; i <= 150; i++) {
            assertFalse(inline.write("item-" + i, "x").outcome().backPressure());
        }
        assertTrue(inline.sys.dirtyEntries() <= 50, "FLUSH_INLINE: the writer pays for a flush instead");
    }

    @Test
    void bugAdminFlushReturnedBeforeAnInFlightBackgroundFlushCommitted() {
        // Found by the real HTTP load run (1 run in about 10): the check right after
        // POST /admin/flush saw version 0 because a background flush had already taken the
        // record and was still waiting for its (slow) commit. The flush now waits for it.
        Settings s = new Settings();
        s.flushIntervalMicros = 0;
        LatencyModel slowBatches = new LatencyModel(2_000, 4_000, 50_000, 100, 0, 1, 500_000);
        WritePoliciesService service = new WritePoliciesService(
                new WritePoliciesService.Config(s, slowBatches, 3, 1_000, 1_000), TimeSource.system(), new Metrics(),
                line -> { });
        try {
            long version = service.write("write-back", "k", "x").version();
            service.pumpOnce(); // a background flush takes the record; its commit takes 50 ms
            LockSupport.parkNanos(5_000_000);
            service.flush("write-back");
            assertEquals(version, service.databaseVersion("write-back", "k"));
        } finally {
            service.stop();
        }
    }

    private static String keyOwnedBy(World w, String node) {
        for (int i = 1; i <= 300; i++) {
            if (w.owner("item-" + i).id().equals(node)) {
                return "item-" + i;
            }
        }
        throw new IllegalStateException("no key on " + node);
    }

    // ---------------------------------------------------------------- mistakes found in a later review

    private static final List<Policy> WRITE_BACKS =
            List.of(Policy.WRITE_BACK, Policy.WRITE_BACK_WAL, Policy.WRITE_BACK_REPLICATED);

    private static void write300(World w) {
        for (int i = 1; i <= 300; i++) {
            w.write("item-" + i, "w" + i);
        }
    }

    /** Runs a node's background flush up to the moment its batch is on the way; returns it. */
    private static Operation flushOnItsWay(World w) {
        Operation flush = w.sys.background(w.clock.micros()).get(0);
        flush.step(w.clock.micros());
        return flush;
    }

    @Test
    void bugAFailedAdminFlushForgotTheDirtyRecords() {
        for (Policy p : WRITE_BACKS) {
            World w = new World(p, World.settings(), 3, 1_000, 300);
            w.write(K, "v1");
            w.db.setDown(true);
            assertThrows(DbException.class, w.sys::flushAll, "the caller must learn that nothing was written");
            assertEquals(1, w.sys.dirtyEntries(), p.id() + ": still dirty, not forgotten");
            w.db.setDown(false);
            w.advanceAndPump(1_100);
            assertEquals("v1", w.db.peek(K).value(), p.id() + ": the next background flush writes it");
            w.write(K, "v2");
            w.advanceAndPump(1_100);
            assertEquals("v2", w.db.peek(K).value(), p.id() + ": the key is not blocked by a flush that ended");
        }
    }

    @Test
    void bugOneRefusedDatabaseCallAtDetectionLostTheReplicaCopies() {
        World w = new World(Policy.WRITE_BACK_REPLICATED, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        write300(w);
        w.sys.crashNode("cache-1");
        w.db.failNextWrites(1);
        assertThrows(DbException.class, () -> w.sys.detectFailure("cache-1", w.clock.micros()));
        assertTrue(w.sys.cluster().ring().nodes().contains("cache-1"), "the ring changes only after the commit");
        assertEquals("db-fallback", w.read(key).outcome().source(), "so no new owner caches the old value");
        Object written = w.sys.detectFailure("cache-1", w.clock.micros()).get("replicaRowsWritten");
        assertEquals(88, written, "the second try still has every copy");
        w.sys.flushAll();
        assertEquals(0, w.checker.lostWriteCount(w.db));
        assertEquals("w" + key.substring(5), w.read(key).outcome().value());
    }

    @Test
    void bugOneRefusedDatabaseCallDuringTheHandOffLostTheCoveringNodesRecords() {
        for (Policy p : WRITE_BACKS) {
            World w = new World(p, World.settings(), 3, 1_000, 300);
            w.sys.crashNode("cache-1");
            w.sys.detectFailure("cache-1", w.clock.micros());
            write300(w);
            w.db.failNextWrites(1);
            assertThrows(DbException.class, () -> w.sys.restartNode("cache-1", w.clock.micros()));
            assertFalse(w.sys.cluster().ring().nodes().contains("cache-1"), p.id() + ": it stays off the ring");
            assertEquals(88, w.sys.restartNode("cache-1", w.clock.micros()).get("handoffRowsFlushed"), p.id());
            w.sys.flushAll();
            assertEquals(0, w.checker.lostWriteCount(w.db), p.id());
        }
    }

    @Test
    void bugARestartBeforeTheDetectionLostTheReplicatedWrites() {
        World w = new World(Policy.WRITE_BACK_REPLICATED, World.settings(), 3, 1_000, 300);
        write300(w);
        w.sys.crashNode("cache-1");
        w.sys.restartNode("cache-1", w.clock.micros()); // back before anybody noticed
        w.sys.flushAll();
        assertEquals(0, w.checker.lostWriteCount(w.db), "the restart writes the copies its replicas hold");
    }

    @Test
    void bugAReadDuringTheFlushOfAnEvictedEntryCachedTheOldValue() {
        for (Policy p : List.of(Policy.WRITE_BACK, Policy.WRITE_BACK_WAL)) {
            World w = new World(p, World.settings(), 1, 10, 300);
            w.write(K, "v1");
            for (int i = 2; i <= 11; i++) {
                w.write("item-" + i, "x"); // the last one evicts item-1: urgent flush
            }
            Operation flush = flushOnItsWay(w);
            assertEquals("v1", w.read(K).outcome().value(), p.id() + ": the database still has v0");
            finish(w, flush);
            assertEquals("v1", w.read(K).outcome().value(), p.id());
            assertEquals(0, w.checker.staleReads(), p.id());
        }
    }

    @Test
    void bugAHandOffIgnoredAFlushOnItsWay() {
        World w = new World(Policy.WRITE_BACK, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        w.sys.crashNode("cache-1");
        w.sys.detectFailure("cache-1", w.clock.micros());
        w.write(key, "v1");
        w.clock.advance(1_000_000);
        Operation flush = flushOnItsWay(w);
        w.sys.restartNode("cache-1", w.clock.micros());
        assertEquals("v1", w.read(key).outcome().value(), "cache-1 must not load (and keep) v0");
        finish(w, flush);
        assertEquals("v1", w.read(key).outcome().value());
        assertEquals(0, w.sys.dirtyEntries());
    }

    @Test
    void bugABatchOfACrashedNodeLandedBehindACachedOldValue() {
        World w = new World(Policy.WRITE_BACK, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        w.write(key, "v1");
        w.clock.advance(1_000_000);
        Operation flush = flushOnItsWay(w);
        w.sys.crashNode("cache-1");
        w.sys.restartNode("cache-1", w.clock.micros());
        assertEquals("v0", w.read(key).outcome().value(), "plain write-back: v1 is only in the batch on its way");
        finish(w, flush);
        w.advanceAndPump(100);
        assertEquals("v1", w.read(key).outcome().value(), "the landed batch invalidates what was cached meanwhile");
    }

    @Test
    void bugAReplicatedWriteWasAcknowledgedWithoutACopy() {
        World w = new World(Policy.WRITE_BACK_REPLICATED, World.settings(), 2, 1_000, 10);
        w.read(K);
        String owner = w.owner(K).id();
        String other = owner.equals("cache-1") ? "cache-2" : "cache-1";
        w.sys.crashNode(other);
        assertEquals("db-fallback", w.write(K, "v1").outcome().source(), "the replica does not answer");
        assertEquals("v1", w.read(K).outcome().value(), "the owner answers, so its old entry goes at once");
        w.sys.detectFailure(other, w.clock.micros());
        assertEquals("db-fallback", w.write(K, "v2").outcome().source(), "alone on the ring: no second node");
        w.sys.crashNode(owner);
        assertEquals(0, w.checker.lostWriteCount(w.db));
    }

    @Test
    void bugAWriteThatWaitedForAnInlineFlushHidANewerOne() {
        Settings s = World.settings();
        s.maxDirty = 2;
        s.flushBatch = 1;
        s.backPressure = Settings.BackPressure.FLUSH_INLINE;
        World w = new World(Policy.WRITE_BACK, s, 1, 1_000, 10);
        w.write("item-2", "x");
        w.write("item-3", "x"); // the buffer is full
        Operation slow = w.sys.write(K, "slow");
        w.clock.advance(slow.step(w.clock.micros())); // its inline flush is on the way
        w.sys.flushAll();
        assertTrue(w.write(K, "newer").outcome().ok());
        w.sys.flushAll();
        w.sys.crashNode("cache-1"); // the entry that would refuse an older version is gone
        w.sys.restartNode("cache-1", w.clock.micros());
        finish(w, slow);
        w.sys.flushAll();
        assertEquals(w.db.peek(K).value(), w.read(K).outcome().value(), "cache and database agree on the last write");
    }

    /** A thread reads the crashed node's keys while the ring changes; true if an old value stays cached. */
    private static boolean readerCachesAnOldValueDuringARingChange(boolean detect) throws InterruptedException {
        World w = new World(Policy.WRITE_BACK_REPLICATED, World.settings(), 3, 10_000, 4_000);
        List<String> moving = new ArrayList<>();
        for (int i = 4_000; i > 0 && moving.size() < 50; i--) {
            if (w.owner("item-" + i).id().equals("cache-1")) {
                moving.add("item-" + i);
            }
        }
        if (!detect) {
            w.sys.crashNode("cache-1");
            w.sys.detectFailure("cache-1", w.clock.micros());
        }
        for (int i = 1; i <= 4_000; i++) {
            w.write("item-" + i, "new");
        }
        if (detect) {
            w.sys.crashNode("cache-1");
        }
        long now = w.clock.micros();
        CountDownLatch reading = new CountDownLatch(1);
        AtomicBoolean stop = new AtomicBoolean();
        Thread reader = new Thread(() -> {
            while (!stop.get()) {
                moving.forEach(k -> readAt(w, k, now));
                reading.countDown();
            }
        });
        reader.start();
        reading.await();
        if (detect) {
            w.sys.detectFailure("cache-1", now);
        } else {
            w.sys.restartNode("cache-1", now);
        }
        stop.set(true);
        reader.join();
        return moving.stream().anyMatch(k -> !"new".equals(readAt(w, k, now)));
    }

    private static String readAt(World w, String key, long now) {
        Operation read = w.sys.read(key);
        while (!read.done()) {
            read.step(now);
        }
        return read.outcome().value();
    }

    @Test
    void bugTheRingChangedBeforeTheDatabaseHadTheRowsSoAReaderCachedTheOldValue() throws InterruptedException {
        for (int round = 0; round < 10; round++) {
            assertFalse(readerCachesAnOldValueDuringARingChange(true), "detection, round " + round);
            assertFalse(readerCachesAnOldValueDuringARingChange(false), "restart, round " + round);
        }
    }

    @Test
    void noStepRunsWhileTheRingIsHalfChanged() throws InterruptedException {
        World w = new World(Policy.WRITE_BACK, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        w.sys.crashNode("cache-1");
        w.sys.detectFailure("cache-1", w.clock.micros());
        w.write(key, "v1"); // dirty on the node that covers for cache-1
        long now = w.clock.micros();
        Operation write = w.sys.write(key, "v2");
        Thread restart = new Thread(() -> w.sys.restartNode("cache-1", now));
        Thread writer = new Thread(() -> write.step(now));
        synchronized (w.db) { // the hand-off stops at its commit: cache-1 is on the ring, but not up yet
            restart.start();
            while (restart.getState() != Thread.State.BLOCKED || !w.owner(key).id().equals("cache-1")) {
                Thread.onSpinWait();
            }
            writer.start();
            while (writer.getState() != Thread.State.WAITING && writer.isAlive()) {
                Thread.onSpinWait();
            }
            assertTrue(writer.isAlive(), "the write waits for the end of the change");
        }
        restart.join();
        writer.join();
        assertEquals("cache-dirty", write.outcome().source(), "then it finds cache-1 up and ready");
        assertEquals("v1", w.db.peek(key).value());
    }

    @Test
    void bugAWriteBegunBeforeAHandOffWasStoredOnTheOldOwner() {
        for (Policy p : List.of(Policy.WRITE_BACK_WAL, Policy.WRITE_BACK_REPLICATED)) {
            World w = new World(p, World.settings(), 3, 1_000, 300);
            String key = keyOwnedBy(w, "cache-1");
            w.sys.crashNode("cache-1");
            w.sys.detectFailure("cache-1", w.clock.micros());
            Operation write = w.sys.write(key, "v1");
            w.clock.advance(write.step(w.clock.micros())); // logged or copied, not stored yet
            w.sys.restartNode("cache-1", w.clock.micros());
            finish(w, write);
            w.record(write, 0);
            assertEquals("v1", w.read(key).outcome().value(), p.id() + ": readers ask the new owner");
            w.advanceAndPump(1_100);
            assertEquals("v1", w.db.peek(key).value(), p.id());
            assertNothingLeftBehind(w);
        }
    }

    @Test
    void bugAWriteThatMovedAwayFromACrashedNodeTookAnOlderWriteOutOfItsLog() {
        Settings s = World.settings();
        s.maxDirty = 2;
        World w = new World(Policy.WRITE_BACK_WAL, s, 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        w.write(key, "v1"); // acknowledged: only the memory and the log of cache-1 have it
        Operation second = w.sys.write(key, "v2");
        w.clock.advance(second.step(w.clock.micros())); // logged, which replaces the record of v1
        w.sys.crashNode("cache-1");
        w.sys.detectFailure("cache-1", w.clock.micros());
        for (int i = 1; i <= 300; i++) {
            if (!key.equals("item-" + i)) {
                w.write("item-" + i, "full"); // the buffers of the other two nodes fill up
            }
        }
        finish(w, second);
        assertTrue(second.outcome().backPressure(), "the second write starts over on the new owner and is refused");
        w.sys.restartNode("cache-1", w.clock.micros());
        assertEquals("v2", w.db.peek(key).value(), "the log has the newest record, so the acknowledged v1 is not lost");
    }

    @Test
    void bugAHandOffLeftLogRecordsAndReplicaCopiesBehind() {
        for (Policy p : List.of(Policy.WRITE_BACK_WAL, Policy.WRITE_BACK_REPLICATED)) {
            World w = new World(p, World.settings(), 3, 1_000, 300);
            w.sys.crashNode("cache-1");
            w.sys.detectFailure("cache-1", w.clock.micros());
            write300(w);
            w.sys.restartNode("cache-1", w.clock.micros());
            w.advanceAndPump(2_000);
            assertNothingLeftBehind(w);
        }
    }

    private static void assertNothingLeftBehind(World w) {
        for (CacheNode n : w.sys.cluster().nodes()) {
            for (String counter : List.of("dirty", "flushing", "walRecords", "replicaCopies")) {
                assertEquals(0, n.stats().get(counter), w.sys.policy().id() + " " + n.id() + " " + counter);
            }
        }
    }

    @Test
    void bugALateWriterCachedAVersionTheDatabaseHadRefused() {
        for (Policy p : List.of(Policy.WRITE_THROUGH, Policy.REFRESH_AHEAD)) {
            World w = new World(p, World.settings(), 1, 10, 300);
            Operation late = w.sys.write(K, "v1");
            late.step(w.clock.micros()); // v1 is sent; its commit is slow
            w.write(K, "v2");
            for (int i = 2; i <= 11; i++) {
                w.read("item-" + i); // evicts item-1
            }
            finish(w, late); // the database keeps v2 and ignores v1
            assertEquals("db+tombstone", late.outcome().source(), p.id() + ": v1 is not cached");
            assertEquals("v2", w.read(K).outcome().value(), p.id());
        }
    }

    /** A reader of one of cache-1's keys has v0 in hand, slowly, while the key changes owner and is written. */
    private static String slowFillAcrossARingChange(Policy p) {
        World w = new World(p, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        Operation slow = w.sys.read(key);
        w.clock.advance(slow.step(w.clock.micros())); // miss on cache-1 (lease 1)
        slow.step(w.clock.micros()); // v0 is on its way back
        w.write(key, "v1"); // cache-1 cancels the lease or keeps a tombstone
        w.sys.crashNode("cache-1");
        w.sys.detectFailure("cache-1", w.clock.micros());
        Operation other = w.sys.read(key);
        w.clock.advance(other.step(w.clock.micros())); // miss on the new owner (its lease 1)
        finish(w, slow);
        finish(w, other);
        return w.read(key).outcome().value();
    }

    @Test
    void bugASlowFillWasAcceptedByANodeThatNeverSawTheMiss() {
        for (Policy p : List.of(Policy.CACHE_ASIDE_LEASES, Policy.READ_THROUGH)) {
            assertEquals("v1", slowFillAcrossARingChange(p), p.id());
        }
        // The same with tombstones, and with a node that restarts too fast to be detected.
        for (Policy p : List.of(Policy.CACHE_ASIDE_VERSIONED, Policy.READ_THROUGH, Policy.CACHE_ASIDE_LEASES)) {
            World w = new World(p, World.settings(), 3, 1_000, 300);
            Operation slow = w.sys.read(K);
            w.clock.advance(slow.step(w.clock.micros()));
            slow.step(w.clock.micros());
            w.write(K, "v1");
            String node = w.owner(K).id();
            w.sys.crashNode(node);
            w.sys.restartNode(node, w.clock.micros());
            finish(w, slow);
            assertEquals("v1", w.read(K).outcome().value(), p.id() + ": the tombstone died with the node");
        }
    }

    @Test
    void bugACutOffNodeCameBackWithOldDirtyRecords() {
        World w = new World(Policy.WRITE_BACK, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        String other = "item-" + (Integer.parseInt(key.substring(5)) + 1);
        while (!w.owner(other).id().equals("cache-1")) {
            other = "item-" + (Integer.parseInt(other.substring(5)) + 1);
        }
        w.write(key, "v1");
        w.write(other, "only cache-1 has this");
        w.sys.cluster().node("cache-1").pause();
        w.sys.detectFailure("cache-1", w.clock.micros());
        w.write(key, "v2");
        w.sys.restartNode("cache-1", w.clock.micros());
        assertEquals("v2", w.read(key).outcome().value(), "not the dirty v1 it still held");
        assertEquals("only cache-1 has this", w.read(other).outcome().value());
        assertEquals(0, w.checker.lostWriteCount(w.db) + w.sys.cluster().node("cache-1").dirtyCount());
    }

    @Test
    void bugALiveNodeCouldBeTakenOffTheRingWithItsDirtyRecords() {
        World w = new World(Policy.WRITE_BACK, World.settings(), 3, 1_000, 300);
        String key = keyOwnedBy(w, "cache-1");
        w.write(key, "v1");
        assertThrows(IllegalStateException.class, () -> w.sys.detectFailure("cache-1", w.clock.micros()));
        assertEquals("v1", w.read(key).outcome().value());
    }

    @Test
    void bugAFailedReadKeptItsLease() {
        World w = new World(Policy.CACHE_ASIDE_LEASES, World.settings(), 1, 1_000, 10);
        w.db.failNextReads(1);
        assertFalse(w.read(K).outcome().ok());
        Outcome next = w.read(K).outcome();
        assertEquals("db", next.source());
        assertEquals(0, w.sys.stats().waits.get(), "the next reader takes a new lease at once");
    }
}
