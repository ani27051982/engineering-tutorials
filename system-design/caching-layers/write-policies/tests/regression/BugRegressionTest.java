package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.WritePoliciesService;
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
import java.util.List;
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
}
