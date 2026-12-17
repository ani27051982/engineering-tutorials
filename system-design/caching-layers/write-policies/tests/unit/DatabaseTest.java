package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.db.Database;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.LatencyModel;
import com.tutorials.writepolicies.db.Row;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The slow in-memory database: latency model, last-writer-wins by version, injected
 * failures.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DatabaseTest {

    private static Database db() {
        Database db = new Database(LatencyModel.fixed(), 1);
        db.preload(List.of(new Row("a", "v0", 0)));
        return db;
    }

    @Test
    void fixedLatencyChargesTwoMillisecondsPerReadAndFourPerWrite() {
        Database db = db();
        assertEquals(2_000, db.read("a").micros());
        assertEquals(4_000, db.writeLatency());
        assertTrue(db.batchLatency(100) > db.writeLatency(), "a batch costs more than one row");
        assertTrue(db.batchLatency(100) < 100 * db.writeLatency(), "but far less than 100 single writes");
    }

    @Test
    void absentItemsReadAsVersionZeroWithNoValue() {
        Row r = db().read("missing").value();
        assertEquals(0, r.version());
        assertEquals(null, r.value());
    }

    @Test
    void conditionalWritesIgnoreAnOlderVersion() {
        Database db = db();
        assertTrue(db.write("a", "v2", 2));
        assertFalse(db.write("a", "v1", 1), "an older version arriving late is ignored");
        assertEquals("v2", db.peek("a").value());
        assertEquals(0L, db.stats().get("versionRegressions"));
    }

    @Test
    void unconditionalWritesLetAnOlderVersionOverwriteAndCountIt() {
        Database db = db();
        db.setConditionalWrites(false);
        db.write("a", "v2", 2);
        db.write("a", "v1", 1);
        assertEquals(1, db.peek("a").version());
        assertEquals(1L, db.stats().get("versionRegressions"));
    }

    @Test
    void batchWritesCountOneCallAndEveryRow() {
        Database db = db();
        int changed = db.writeBatch(List.of(new Row("a", "x", 3), new Row("b", "y", 4), new Row("c", "z", 5)));
        assertEquals(3, changed);
        assertEquals(1, db.writeCalls());
        assertEquals(3, db.rowsWritten());
    }

    @Test
    void injectedFailuresAndOutagesThrow() {
        Database db = db();
        db.failNextWrites(1);
        assertThrows(DbException.class, () -> db.write("a", "x", 1));
        assertTrue(db.write("a", "x", 1), "only the next write fails");
        db.failNextReads(1);
        assertThrows(DbException.class, () -> db.read("a"));
        db.setDown(true);
        assertThrows(DbException.class, () -> db.read("a"));
        db.setDown(false);
        assertEquals("x", db.read("a").value().value());
    }
}
