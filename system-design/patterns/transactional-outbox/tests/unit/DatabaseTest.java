package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.store.ConflictException;
import com.tutorials.outbox.store.CrashPoint;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.store.WalRecord;
import com.tutorials.outbox.support.VirtualClock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The write-ahead log, atomic commit, crash recovery, optimistic versions, row locks,
 * checkpoints and replication slots.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DatabaseTest {

    private final Database db = new Database(new VirtualClock());

    @Test
    void commitAppendsChangesThenACommitRecordThenApplies() {
        Transaction tx = db.begin();
        tx.put("a", "k1", "v1");
        tx.put("b", "k2", "v2");
        assertNull(db.get("a", "k1"), "nothing is visible before commit");
        assertEquals("v1", tx.get("a", "k1"), "but the transaction reads its own writes");
        tx.commit();
        List<WalRecord.Kind> kinds = new ArrayList<>();
        db.wal().readFrom(1, 10).forEach(r -> kinds.add(r.kind()));
        assertEquals(List.of(WalRecord.Kind.PUT, WalRecord.Kind.PUT, WalRecord.Kind.COMMIT), kinds);
        assertEquals("v2", db.get("b", "k2"));
    }

    @Test
    void crashBeforeTheCommitRecordLosesTheWholeTransaction() {
        db.crashOnNextCommit(CrashPoint.AFTER_CHANGES_BEFORE_COMMIT_RECORD);
        Transaction tx = db.begin();
        tx.put("orders", "o-1", "order");
        tx.put("outbox", "e-1", "event");
        assertThrows(SimulatedCrashException.class, tx::commit);
        assertTrue(db.isCrashed());
        assertThrows(SimulatedCrashException.class, () -> db.get("orders", "o-1"), "down until recovery");
        assertEquals(0, db.recover());
        assertNull(db.get("orders", "o-1"));
        assertNull(db.get("outbox", "e-1"));
    }

    @Test
    void crashAfterTheCommitRecordKeepsTheWholeTransaction() {
        db.crashOnNextCommit(CrashPoint.AFTER_COMMIT_RECORD_BEFORE_APPLY);
        Transaction tx = db.begin();
        tx.put("orders", "o-1", "order");
        tx.put("outbox", "e-1", "event");
        assertThrows(SimulatedCrashException.class, tx::commit);
        assertEquals(1, db.recover());
        assertEquals("order", db.get("orders", "o-1"));
        assertEquals("event", db.get("outbox", "e-1"));
    }

    @Test
    void recoveryStartsFromTheCheckpointAndKeepsSequencesAndVersions() {
        Transaction t1 = db.begin();
        t1.put("t", "k", "v1");
        t1.commit();
        assertEquals(1, db.nextVal("s"));
        db.checkpoint();
        assertEquals(0, db.wal().size(), "no slot: the log is truncated up to the checkpoint");
        Transaction t2 = db.begin();
        t2.putIfVersion("t", "k", "v2", 1);
        t2.commit();
        assertEquals(2, db.nextVal("s"));
        db.crash();
        db.recover();
        assertEquals("v2", db.get("t", "k"));
        assertEquals(3, db.nextVal("s"), "sequences never hand out a value twice");
        Transaction t3 = db.begin();
        t3.putIfVersion("t", "k", "v3", 2);
        t3.commit();
    }

    @Test
    void optimisticVersionCheckPreventsTheLostUpdateABlindWriteAllows() {
        Transaction setup = db.begin();
        setup.put("acct", "a", 100);
        setup.commit();
        // blind writes: both read 100, both write; one update is silently lost
        Transaction b1 = db.begin();
        Transaction b2 = db.begin();
        int r1 = (Integer) b1.get("acct", "a");
        int r2 = (Integer) b2.get("acct", "a");
        b1.put("acct", "a", r1 + 10);
        b2.put("acct", "a", r2 + 20);
        b1.commit();
        b2.commit();
        assertEquals(120, db.get("acct", "a"), "the +10 is lost: 130 was expected");

        // versioned writes: the second commit is refused and retried on fresh data
        Transaction v1 = db.begin();
        Transaction v2 = db.begin();
        long ver1 = v1.version("acct", "a");
        long ver2 = v2.version("acct", "a");
        v1.putIfVersion("acct", "a", (Integer) v1.get("acct", "a") + 10, ver1);
        v2.putIfVersion("acct", "a", (Integer) v2.get("acct", "a") + 20, ver2);
        v1.commit();
        assertThrows(ConflictException.class, v2::commit);
        Transaction retry = db.begin();
        retry.putIfVersion("acct", "a", (Integer) retry.get("acct", "a") + 20, retry.version("acct", "a"));
        retry.commit();
        assertEquals(150, db.get("acct", "a"));
        assertEquals(1, db.stats().conflicts());
    }

    @Test
    void scanReportsRowsLockedByOtherTransactionsSoTheyCanBeSkipped() {
        Transaction setup = db.begin();
        for (String k : List.of("1", "2", "3")) {
            setup.put("q", k, "job-" + k);
        }
        setup.commit();
        Transaction a = db.begin();
        assertTrue(a.tryLock("q", "1"));
        Transaction b = db.begin();
        List<String> lockedSeen = new ArrayList<>();
        List<String> taken = new ArrayList<>();
        b.scan("q", "", "\uffff", (k, v, locked) -> {
            if (locked) {
                lockedSeen.add(k);
            } else if (b.tryLock("q", k)) {
                taken.add(k);
            }
            return true;
        });
        assertEquals(List.of("1"), lockedSeen);
        assertEquals(List.of("2", "3"), taken);
        assertFalse(a.tryLock("q", "2"), "b holds 2 now");
        b.abort();
        assertTrue(a.tryLock("q", "2"), "abort releases the locks");
        assertEquals(1, db.stats().scans());
        assertEquals(3, db.stats().rowsScanned());
    }

    @Test
    void aSlotPinsTheLogUntilItsReaderAdvances() {
        long slot = db.createSlot("cdc");
        for (int i = 0; i < 5; i++) {
            Transaction tx = db.begin();
            tx.put("t", "k" + i, i);
            tx.commit();
        }
        db.checkpoint();
        assertEquals(10, db.wal().size(), "nothing truncated: the slot is still at " + slot);
        db.advanceSlot("cdc", 6);
        db.checkpoint();
        assertEquals(4, db.wal().size());
        assertThrows(IllegalStateException.class, () -> db.wal().readFrom(1, 10), "truncated records are gone");
        db.advanceSlot("cdc", 2);
        assertEquals(6, db.slotPosition("cdc"), "a slot never moves backwards");
    }

    @Test
    void insertThenDeleteInOneTransactionIsTwoLogRecords() {
        Transaction tx = db.begin();
        tx.put("outbox", "e1", "event");
        tx.delete("outbox", "e1");
        assertNull(tx.get("outbox", "e1"));
        tx.commit();
        assertNull(db.get("outbox", "e1"));
        assertEquals(3, db.wal().size(), "PUT, DELETE, COMMIT");
    }
}
