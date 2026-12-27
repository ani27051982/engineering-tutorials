package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.examples.World;
import com.tutorials.writepolicies.policy.Operation;
import com.tutorials.writepolicies.policy.Outcome;
import com.tutorials.writepolicies.policy.Policy;
import com.tutorials.writepolicies.policy.Settings;
import com.tutorials.writepolicies.sim.Scheduler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Each policy on a virtual clock, one request at a time: where reads are served from, when
 * the database sees a write, what a write costs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PoliciesTest {

    private static final String K = "item-1";

    static Policy[] served() {
        return Policy.served().toArray(new Policy[0]);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("served")
    void everyPolicyReadsItsOwnWriteWithNoFaults(Policy p) {
        World w = new World(p, World.settings(), 3, 1_000, 10);
        w.read(K);
        for (int i = 1; i <= 5; i++) {
            Outcome wr = w.write(K, "v" + i).outcome();
            assertTrue(wr.ok());
            Outcome rd = w.read(K).outcome();
            assertEquals("v" + i, rd.value(), p.id());
            assertEquals(wr.version(), rd.version());
        }
        w.advanceAndPump(2_000);
        assertEquals("v5", w.db.peek(K).value(), "after background work the database has the last write");
        assertEquals(0, w.checker.staleReads());
        assertEquals(0, w.checker.lostWriteCount(w.db));
    }

    @Test
    void cacheAsideMissesOnceThenHits() {
        World w = new World(Policy.CACHE_ASIDE, World.settings(), 1, 100, 10);
        Outcome first = w.read(K).outcome();
        Outcome second = w.read(K).outcome();
        assertEquals("db", first.source());
        assertEquals("cache", second.source());
        assertEquals(1, w.db.reads());
    }

    @Test
    void cacheAsideWriteDeletesSoTheNextReadMisses() {
        World w = new World(Policy.CACHE_ASIDE, World.settings(), 1, 100, 10);
        w.read(K);
        assertEquals("db+delete", w.write(K, "v1").outcome().source());
        assertEquals("db", w.read(K).outcome().source());
    }

    @Test
    void writeThroughUpdatesTheCacheSoTheNextReadHits() {
        World w = new World(Policy.WRITE_THROUGH, World.settings(), 1, 100, 10);
        assertEquals("db+cache", w.write(K, "v1").outcome().source());
        assertEquals("cache", w.read(K).outcome().source());
        assertEquals(0, w.db.reads());
    }

    @Test
    void writeBackAcknowledgesFromTheCacheAndTheDatabaseCatchesUpAtTheFlush() {
        World w = new World(Policy.WRITE_BACK, World.settings(), 1, 100, 10);
        var r = w.write(K, "v1");
        assertEquals("cache-dirty", r.outcome().source());
        assertTrue(r.micros() < 1_000, "acknowledged after one cache round trip: " + r.micros());
        assertEquals("v0", w.db.peek(K).value(), "the database does not have it yet");
        w.advanceAndPump(1_100);
        assertEquals("v1", w.db.peek(K).value());
    }

    @Test
    void writeBackWithALogPaysTheLogAppend() {
        World plain = new World(Policy.WRITE_BACK, World.settings(), 1, 100, 10);
        World logged = new World(Policy.WRITE_BACK_WAL, World.settings(), 1, 100, 10);
        assertTrue(logged.write(K, "v1").micros() > plain.write(K, "v1").micros());
        assertEquals(1, logged.owner(K).wal().size());
    }

    @Test
    void writeBackRejectsWritesWhenTheDirtyBufferIsFull() {
        Settings s = World.settings();
        s.maxDirty = 3;
        World w = new World(Policy.WRITE_BACK, s, 1, 100, 10);
        for (int i = 1; i <= 3; i++) {
            assertTrue(w.write("item-" + i, "x").outcome().ok());
        }
        Outcome refused = w.write("item-4", "x").outcome();
        assertFalse(refused.ok());
        assertTrue(refused.backPressure());
    }

    @Test
    void refreshAheadReloadsAHotKeyBeforeItExpires() {
        Settings s = World.settings();
        s.ttlMicros = 1_000_000;
        World w = new World(Policy.REFRESH_AHEAD, s, 1, 100, 10);
        w.read(K);
        w.clock.advance(850_000); // past 80% of the TTL
        assertEquals("cache", w.read(K).outcome().source());
        w.advanceAndPump(10);
        assertEquals(1, w.sys.stats().refreshes.get());
        w.clock.advance(500_000); // the original entry would have expired by now
        assertEquals("cache", w.read(K).outcome().source(), "the refreshed entry is still live");
    }

    @Test
    void readThroughLoadsOnceForConcurrentMisses() {
        World w = new World(Policy.READ_THROUGH, World.settings(), 1, 100, 10);
        Scheduler s = new Scheduler(w.clock);
        for (int i = 0; i < 5; i++) {
            s.start(w.sys.read(K), 0); // all miss before the first load has returned
        }
        for (Operation op : s.runAll()) {
            assertEquals("v0", op.outcome().value());
        }
        assertEquals(1, w.db.reads());
        assertTrue(w.sys.stats().waits.get() >= 4, "the other four waited for that load");
    }

    @Test
    void policyIdsAndAliasesParse() {
        assertEquals(Policy.READ_THROUGH, Policy.parse("write-around"));
        assertEquals(Policy.WRITE_BACK, Policy.parse("Write-Behind"));
        assertEquals(Policy.WRITE_THROUGH, Policy.parse("write-through"));
        assertThrows(IllegalArgumentException.class, () -> Policy.parse("write-sideways"));
        assertEquals(9, Policy.served().size());
        assertTrue(Policy.served().stream().noneMatch(p -> p == Policy.CACHE_ASIDE_SET),
                "the bug variants are not served over HTTP");
    }
}
