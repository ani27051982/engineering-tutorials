package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.app.AppServer;
import com.tutorials.changelog.app.AppServer.Source;
import com.tutorials.changelog.cache.CacheCluster;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.consistency.Audit;
import com.tutorials.changelog.consistency.StalenessTracker;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.Database;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.Latency;
import com.tutorials.changelog.support.VirtualClock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The read and write path of the app server, and the instruments that judge it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AppServerTest {

    private final VirtualClock clock = new VirtualClock();
    private final Database db = new Database(2, clock);
    private final CacheCluster cluster = new CacheCluster(2, CacheNode.Config.standard());
    private final List<Change> commits = new ArrayList<>();
    private Runnable duringPause = () -> { };
    private final AppServer app = new AppServer(db, cluster, clock, micros -> {
        clock.advance(micros);
        duringPause.run();
    }, Latency.fixed(), 1, commits::add);

    private void write(String id, String category, String value, boolean deleteKeys) {
        app.write(id, category, value, deleteKeys, CrashPlan.none());
    }

    @Test
    void aMissReadsTheDatabaseAndTheNextReadHits() {
        write("a", "shoes", "v1", true);
        long t0 = clock.micros();
        assertEquals(new AppServer.Answer("v1", 1, Source.DATABASE), app.read("item:a"));
        assertEquals(2_500, clock.micros() - t0, "cache, database, cache");
        t0 = clock.micros();
        assertEquals(new AppServer.Answer("v1", 1, Source.CACHE), app.read("item:a"));
        assertEquals(250, clock.micros() - t0);
        assertEquals(1, db.reads());
    }

    @Test
    void aMissingRowIsNotCached() {
        assertNull(app.read("item:none").value());
        assertEquals(0, Audit.cachedKeys(cluster));
    }

    @Test
    void aNodeThatIsAwayCostsADatabaseReadAndNoFill() {
        write("a", "shoes", "v1", true);
        cluster.nodes().forEach(CacheNode::cut);
        assertEquals(Source.DATABASE_NODE_AWAY, app.read("item:a").source());
        assertEquals(0, app.fillsFailed());
    }

    @Test
    void aNodeThatGoesAwayDuringTheReadStillGivesAnAnswer() {
        write("a", "shoes", "v1", true);
        duringPause = () -> {
            if (db.reads() == 1) {
                cluster.nodes().forEach(CacheNode::cut);
            }
        };
        assertEquals(new AppServer.Answer("v1", 1, Source.DATABASE), app.read("item:a"));
        assertEquals(1, app.fillsFailed());
    }

    @Test
    void aWriteDeletesTheKeysOnlyWhenItIsAskedTo() {
        write("a", "shoes", "v1", true);
        assertEquals(2, app.deletesSent());
        app.read("item:a");
        app.read("category:shoes");
        write("a", null, "v2", false);
        assertEquals(List.of("category:shoes", "item:a"), Audit.staleKeys(db, cluster, clock.micros()));
        write("a", null, "v3", true);
        assertEquals(List.of(), Audit.staleKeys(db, cluster, clock.micros()));
        assertEquals(4, app.deletesSent());
        assertEquals(3, commits.size(), "the witness sees every commit");
    }

    @Test
    void deletesThatDoNotArriveAreCountedAndDoNotFailTheWrite() {
        write("a", "shoes", "v1", false);
        cluster.nodes().forEach(CacheNode::cut);
        write("a", "bags", "v2", true);
        assertEquals("v2", db.peek("item:a").value());
        assertEquals(3, app.deletesFailed());
    }

    @Test
    void removingAnItemDeletesItsKeys() {
        write("a", "shoes", "v1", true);
        app.read("item:a");
        assertTrue(app.remove("a", true).isPresent());
        assertNull(app.read("item:a").value());
        assertEquals(Optional.empty(), app.remove("a", true));
        assertFalse(cluster.owner("item:a").entries().containsKey("item:a"));
    }

    @Test
    void anAnswerIsStaleOnlyWhenTheCommitCameBeforeTheRead() {
        StalenessTracker tracker = new StalenessTracker(2);
        Change first = db.put("a", "shoes", "v1");
        clock.advance(1_000);
        Change second = db.put("a", null, "v2");
        tracker.committed(first);
        tracker.committed(second);
        assertEquals(0, tracker.read("item:a", first.version(), second.committedAt()), "at the same moment");
        assertEquals(500, tracker.read("item:a", first.version(), second.committedAt() + 500));
        assertEquals(0, tracker.read("item:a", second.version(), second.committedAt() + 500));
        assertEquals(0, tracker.read("item:unknown", 0, clock.micros()));
        assertEquals(1, tracker.staleReads());
        clock.advance(1_000);
        tracker.committed(db.put("a", null, "v3"));
        // The first change is no longer remembered, so the age is counted from the second one.
        assertEquals(1_000, tracker.read("item:a", 0, second.committedAt() + 1_000));
        assertEquals(1_000, tracker.longestMicros());
    }

    @Test
    void theAuditSkipsEntriesThatNobodyCanReadAnyMore() {
        write("a", "shoes", "v1", false);
        app.read("item:a");
        write("a", null, "v2", false);
        long ttl = CacheNode.Config.standard().ttlMicros();
        assertEquals(List.of("item:a"), Audit.staleKeys(db, cluster, clock.micros()));
        assertEquals(List.of(), Audit.staleKeys(db, cluster, clock.micros() + ttl));
    }
}
