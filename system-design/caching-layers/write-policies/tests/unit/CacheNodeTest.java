package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.cache.CacheNode.LeaseResult;
import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.Row;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One cache node: TTLs, LRU eviction, versioned sets, tombstones, leases, single-flight
 * loads, the write-back dirty buffer and crashes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CacheNodeTest {

    private static final long TTL = 1_000_000;

    @Test
    void entriesExpireAfterTheirTtl() {
        CacheNode n = new CacheNode("c", 10);
        n.set("a", "x", 1, TTL, 0);
        assertNotNull(n.get("a", TTL - 1));
        assertNull(n.get("a", TTL), "expired at exactly its TTL");
        assertEquals(1, n.hits());
        assertEquals(1, n.misses());
    }

    @Test
    void leastRecentlyUsedEntryIsEvictedFirst() {
        CacheNode n = new CacheNode("c", 2);
        n.set("a", "x", 1, TTL, 0);
        n.set("b", "y", 1, TTL, 0);
        n.get("a", 1); // a is now the most recently used
        n.set("c", "z", 1, TTL, 2);
        assertNotNull(n.peek("a"));
        assertNull(n.peek("b"));
        assertEquals(2, n.size());
    }

    @Test
    void setIfNewerRefusesAnOlderVersion() {
        CacheNode n = new CacheNode("c", 10);
        assertTrue(n.setIfNewer("a", "v2", 2, TTL, 0));
        assertFalse(n.setIfNewer("a", "v1", 1, TTL, 1));
        assertEquals("v2", n.get("a", 2).value());
        assertEquals(1, n.staleSetsRejected());
    }

    @Test
    void aTombstoneIsAMissButStillRefusesOlderFills() {
        CacheNode n = new CacheNode("c", 10);
        n.set("a", "v0", 0, TTL, 0);
        n.invalidate("a", 5, TTL, 1);
        assertNull(n.get("a", 2), "a tombstone reads as a miss");
        assertFalse(n.setIfNewer("a", "v0", 0, TTL, 3), "a slow reader cannot put v0 back");
        assertTrue(n.setIfNewer("a", "v5", 5, TTL, 4), "the reader that saw v5 can fill");
    }

    @Test
    void leasesLetOneReaderFillAndMakeTheOthersWait() {
        CacheNode n = new CacheNode("c", 10);
        LeaseResult first = n.getOrLease("a", 0, 100_000);
        assertInstanceOf(LeaseResult.Granted.class, first);
        assertInstanceOf(LeaseResult.Wait.class, n.getOrLease("a", 10, 100_000));
        long token = ((LeaseResult.Granted) first).token();
        assertTrue(n.setWithLease("a", "v0", 0, token, TTL, 20));
        assertInstanceOf(LeaseResult.Hit.class, n.getOrLease("a", 30, 100_000));
    }

    @Test
    void aDeleteCancelsTheLeaseSoTheSlowReaderCannotFill() {
        CacheNode n = new CacheNode("c", 10);
        long token = ((LeaseResult.Granted) n.getOrLease("a", 0, 100_000)).token();
        n.delete("a"); // a writer committed and deleted
        assertFalse(n.setWithLease("a", "v0", 0, token, TTL, 10));
        assertNull(n.peek("a"));
    }

    @Test
    void anExpiredLeaseIsReplaced() {
        CacheNode n = new CacheNode("c", 10);
        n.getOrLease("a", 0, 100_000);
        assertInstanceOf(LeaseResult.Granted.class, n.getOrLease("a", 100_000, 100_000),
                "a reader that died holding the lease does not block the key forever");
    }

    @Test
    void singleFlightLoadsAllowOneLoaderUntilItEndsOrTimesOut() {
        CacheNode n = new CacheNode("c", 10);
        assertTrue(n.tryStartLoad("a", 0, 100_000));
        assertFalse(n.tryStartLoad("a", 50_000, 100_000));
        assertTrue(n.loading("a"));
        n.endLoad("a");
        assertTrue(n.tryStartLoad("a", 60_000, 100_000));
        assertTrue(n.tryStartLoad("a", 200_000, 100_000), "a load older than the timeout is replaced");
    }

    @Test
    void writesToADirtyKeyCoalesceIntoOneRecord() {
        CacheNode n = new CacheNode("c", 10);
        for (int v = 1; v <= 5; v++) {
            n.writeDirty("a", "v" + v, v, TTL, v);
        }
        assertEquals(1, n.dirtyCount());
        assertEquals(4, n.coalesced());
        List<Row> batch = n.takeFlushBatch(10, true, 10);
        assertEquals(List.of(new Row("a", "v5", 5)), batch, "only the newest version goes to the database");
    }

    @Test
    void flushIsDueWhenTheOldestRecordWaitedTheIntervalOrABatchIsFull() {
        CacheNode n = new CacheNode("c", 100);
        n.writeDirty("a", "x", 1, TTL, 0);
        assertFalse(n.flushDue(50_000, 100_000, 10));
        assertTrue(n.flushDue(100_000, 100_000, 10));
        for (int i = 0; i < 9; i++) {
            n.writeDirty("k" + i, "x", 2 + i, TTL, 60_000);
        }
        assertTrue(n.flushDue(60_000, 100_000, 10), "ten records ready make a full batch");
    }

    @Test
    void orderedFlushKeepsOneVersionOfAKeyInFlight() {
        CacheNode n = new CacheNode("c", 10);
        n.writeDirty("a", "v1", 1, TTL, 0);
        List<Row> first = n.takeFlushBatch(10, true, 0);
        n.writeDirty("a", "v2", 2, TTL, 1);
        assertTrue(n.takeFlushBatch(10, true, 2).isEmpty(), "v2 waits until the v1 flush ends");
        assertEquals(1, n.takeFlushBatch(10, false, 2).size(), "unordered: both are on their way at once");
        n.flushSucceeded(first);
    }

    @Test
    void aFailedFlushPutsTheRecordBackUnlessANewerWriteArrived() {
        CacheNode n = new CacheNode("c", 10);
        n.writeDirty("a", "v1", 1, TTL, 0);
        n.writeDirty("b", "v1", 2, TTL, 0);
        List<Row> batch = n.takeFlushBatch(10, true, 0);
        n.writeDirty("b", "v2", 3, TTL, 1);
        n.flushFailed(batch, 500);
        assertEquals(2, n.dirtyCount());
        assertTrue(n.takeFlushBatch(10, true, 100).stream().noneMatch(r -> r.key().equals("a")),
                "the failed record waits for its back-off");
        assertEquals(3, n.getIncludingDirty("b", 2).version(), "b keeps the newer write, not the failed v1");
    }

    @Test
    void anEvictedDirtyEntryIsFlushedUrgentlyAndStaysReadable() {
        CacheNode n = new CacheNode("c", 1);
        n.writeDirty("a", "x", 1, TTL, 0);
        n.set("b", "y", 2, TTL, 1); // evicts a
        assertNull(n.peek("a"));
        assertEquals(1, n.dirtyEvictions());
        assertEquals("x", n.getIncludingDirty("a", 2).value(), "the dirty record still answers reads");
        assertTrue(n.flushDue(2, 100_000_000, 100), "urgent: flushed at the next chance");
    }

    @Test
    void droppingAnEvictedDirtyEntryLosesIt() {
        CacheNode n = new CacheNode("c", 1);
        n.setFlushOnEviction(false);
        n.writeDirty("a", "x", 1, TTL, 0);
        n.set("b", "y", 2, TTL, 1);
        assertEquals(0, n.dirtyCount());
        assertEquals(1, n.dirtyDropped());
    }

    @Test
    void aCrashLosesEntriesAndDirtyRecordsButNotTheLog() {
        CacheNode n = new CacheNode("c", 10);
        n.walAppend(new Row("a", "x", 1));
        n.writeDirty("a", "x", 1, TTL, 0);
        n.crash();
        assertFalse(n.isUp());
        assertThrows(CacheUnavailableException.class, () -> n.get("a", 1));
        assertEquals(1, n.wal().pending().size(), "the log is on disk");
        n.resume(false);
        assertNull(n.get("a", 2));
        assertEquals(0, n.dirtyCount());
    }

    @Test
    void injectedFailuresHitTheNextCalls() {
        CacheNode n = new CacheNode("c", 10);
        n.failNext(1);
        assertThrows(CacheUnavailableException.class, () -> n.set("a", "x", 1, TTL, 0));
        n.set("a", "x", 1, TTL, 0);
        assertEquals("x", n.get("a", 1).value());
    }

    @Test
    void replicasAreDroppedAfterTheFlushAndTakenWhenThePrimaryDies() {
        CacheNode n = new CacheNode("c", 10);
        n.storeReplica("p", new Row("a", "x", 1));
        n.storeReplica("p", new Row("b", "y", 2));
        n.dropReplica("a", 1);
        assertEquals(List.of(new Row("b", "y", 2)), n.replicasOf("p"), "still held: the database may refuse them");
        n.dropReplica("b", 2);
        assertTrue(n.replicasOf("p").isEmpty());
    }

    @Test
    void aReplicaCopyFollowsTheKeyToItsNewOwner() {
        CacheNode n = new CacheNode("c", 10);
        n.storeReplica("p", new Row("a", "x", 1));
        n.storeReplica("q", new Row("a", "x", 1)); // the key moved to q before p stored the write
        assertTrue(n.replicasOf("p").isEmpty());
        assertEquals(List.of(new Row("a", "x", 1)), n.replicasOf("q"));
    }

    @Test
    void aRowBeingFlushedStaysReadableAndRefusesAnOlderFill() {
        CacheNode n = new CacheNode("c", 1);
        n.writeDirty("a", "v1", 1, TTL, 0);
        n.set("b", "y", 2, TTL, 1); // evicts a
        List<Row> batch = n.takeFlushBatch(10, true, 2);
        assertEquals("v1", n.getIncludingDirty("a", 3).value());
        assertFalse(n.setIfNewer("a", "v0", 0, TTL, 3), "a slow reader's fill of the old row");
        n.flushSucceeded(batch);
        assertEquals(0, n.dirtyCount());
        assertNull(n.getIncludingDirty("a", 4), "now the database has it: a normal miss");
    }

    @Test
    void theLogKeepsOnlyTheNewestRecordOfAKey() {
        CacheNode n = new CacheNode("c", 10);
        n.walAppend(new Row("a", "v1", 1));
        n.walAppend(new Row("b", "v2", 2));
        for (int v = 3; v <= 1_000; v++) {
            n.walAppend(new Row("a", "v" + v, v));
        }
        n.walAppend(new Row("a", "late", 5)); // an older writer appends last
        assertEquals(List.of(new Row("b", "v2", 2), new Row("a", "v1000", 1_000)), n.wal().pending());
        n.wal().trim("a", 999);
        assertEquals(2, n.wal().size(), "v1000 is not in the database yet");
        n.wal().trim("a", 1_000);
        assertEquals(1, n.wal().size());
    }

    @Test
    void anInvalidationDropsTheOvertakenDirtyRecordAndItsLogRecord() {
        CacheNode n = new CacheNode("c", 10);
        n.walAppend(new Row("a", "v1", 1));
        n.writeDirty("a", "v1", 1, TTL, 0);
        n.invalidate("a", 2, TTL, 1); // version 2 went straight to the database
        assertEquals(0, n.dirtyCount());
        assertEquals(0, n.wal().size());
        assertNull(n.getIncludingDirty("a", 2));
    }

    @Test
    void handOffReturnsDirtyRowsAndDropsEntriesThisNodeNoLongerOwns() {
        CacheNode n = new CacheNode("c", 10);
        n.writeDirty("mine", "x", 1, TTL, 0);
        n.writeDirty("theirs", "y", 2, TTL, 0);
        List<Row> moved = n.handOff(k -> k.equals("mine"));
        assertEquals(List.of(new Row("theirs", "y", 2)), moved);
        assertNull(n.peek("theirs"));
        assertNotNull(n.peek("mine"));
    }
}
