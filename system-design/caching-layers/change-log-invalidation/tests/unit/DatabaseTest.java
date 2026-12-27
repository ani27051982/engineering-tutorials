package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.CommitLog;
import com.tutorials.changelog.db.Database;
import com.tutorials.changelog.db.LogTruncatedException;
import com.tutorials.changelog.db.Row;
import com.tutorials.changelog.support.VirtualClock;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The table, its commit log and the mapping from changes to cache keys.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DatabaseTest {

    private final VirtualClock clock = new VirtualClock();
    private final Database db = new Database(1, clock);

    @Test
    void everyCommitIsInTheLogWithBothRowImages() {
        db.put("a", "shoes", "v1");
        clock.advance(10);
        Change change = db.put("a", "bags", "v2");
        assertEquals(new Change(0, 1, 2, new Row("a", "shoes", "v1"), new Row("a", "bags", "v2"), 1_000_010), change);
        assertEquals(change, db.log(0).read(1, 10, Long.MAX_VALUE).get(0));
        assertEquals(2, db.version());
        assertEquals(2, db.writes());
    }

    @Test
    void theCategoryIsKeptWhenItIsNotGiven() {
        assertEquals("general", db.put("a", null, "v1").after().category());
        db.put("a", "shoes", "v2");
        assertEquals("shoes", db.put("a", null, "v3").after().category());
    }

    @Test
    void readsReturnTheValueAndTheVersionTheyWereMadeAt() {
        db.put("b", "shoes", "v1");
        db.put("a", "shoes", "v1");
        db.put("c", "bags", "v1");
        assertEquals("a=v1,b=v1", db.read("category:shoes").value());
        assertEquals(3, db.read("item:b").version(), "the version of the last commit, not of the row");
        assertNull(db.read("item:zz").value());
        assertNull(db.read("category:zz").value());
        assertEquals(4, db.reads());
        db.peek("item:a");
        assertEquals(4, db.reads(), "peek is not counted");
    }

    @Test
    void deletingARowLogsItAndEmptiesItsList() {
        db.put("a", "shoes", "v1");
        db.put("b", "bags", "v1");
        Change gone = db.delete("a");
        assertNull(gone.after());
        assertEquals("a", gone.before().id());
        assertNull(db.read("category:shoes").value());
        assertEquals(List.of("item:b", "category:bags"), db.keys());
        assertNull(db.delete("a"), "nothing to delete");
        assertEquals(3, db.log(0).next(), "and nothing logged for it");
    }

    @Test
    void theLogIsReadByPositionLimitAndAge() {
        CommitLog log = db.log(0);
        for (int i = 0; i < 5; i++) {
            db.put("p" + i, "c", "v");
            clock.advance(100);
        }
        assertEquals(List.of(1L, 2L), log.read(1, 2, Long.MAX_VALUE).stream().map(Change::position).toList());
        assertEquals(3, log.read(0, 10, 1_000_250).size(), "the commits at +300 and +400 are too young");
        assertEquals(List.of(), log.read(5, 10, Long.MAX_VALUE), "the end of the log");
    }

    @Test
    void aTruncatedLogRefusesOldPositionsAndKeepsItsNumbers() {
        CommitLog log = db.log(0);
        for (int i = 0; i < 5; i++) {
            db.put("p" + i, "c", "v");
        }
        log.truncateBefore(3);
        assertEquals(3, log.first());
        assertEquals(5, log.next());
        assertEquals(3, log.read(3, 10, Long.MAX_VALUE).get(0).position());
        LogTruncatedException e = assertThrows(LogTruncatedException.class, () -> log.read(2, 10, Long.MAX_VALUE));
        assertEquals("position 2 was removed; the log starts at 3", e.getMessage());
        assertEquals(3, log.oldestFrom(2).position(), "the oldest one left");
        assertEquals(4, log.oldestFrom(4).position());
        assertNull(log.oldestFrom(5));
        log.truncateBefore(1);
        assertEquals(3, log.first(), "it never grows back");
        log.truncateBefore(99);
        assertEquals(5, log.first());
        assertEquals(5, log.lastVersion(), "known even when the records are gone");
    }

    @Test
    void partitionsKeepTheOrderOfOneItemAndVersionsGrowOverAll() {
        Database sharded = new Database(4, clock);
        for (int i = 0; i < 200; i++) {
            sharded.put("p" + i % 20, "c", "v" + i);
        }
        assertEquals(4, sharded.partitions());
        long records = 0;
        for (int p = 0; p < 4; p++) {
            List<Change> log = sharded.log(p).read(0, 1_000, Long.MAX_VALUE);
            records += log.size();
            for (int i = 1; i < log.size(); i++) {
                assertTrue(log.get(i - 1).version() < log.get(i).version());
            }
        }
        assertEquals(200, records);
        assertEquals(200, sharded.version());
    }

    @Test
    void insertUpdateMoveAndDeleteMapToTheirKeys() {
        assertEquals(Set.of("item:a", "category:shoes"), CacheKeys.of(db.put("a", "shoes", "v1")));
        assertEquals(Set.of("item:a", "category:shoes"), CacheKeys.of(db.put("a", null, "v2")));
        assertEquals(Set.of("item:a", "category:shoes", "category:bags"), CacheKeys.of(db.put("a", "bags", "v2")));
        assertEquals(Set.of("item:a", "category:bags"), CacheKeys.of(db.delete("a")));
    }
}
