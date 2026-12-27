package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.CatalogService;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.cache.Delete;
import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.CommitLog;
import com.tutorials.changelog.db.Snapshot;
import com.tutorials.changelog.examples.World;
import com.tutorials.changelog.invalidation.Checkpoint;
import com.tutorials.changelog.invalidation.Invalidator;
import com.tutorials.changelog.invalidation.Invalidator.Overflow;
import com.tutorials.changelog.invalidation.Invalidator.SavePoint;
import com.tutorials.changelog.invalidation.LogLag;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.Latency;
import com.tutorials.changelog.support.SimulatedCrash;
import com.tutorials.changelog.support.VirtualClock;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Mistakes that are easy to make again. Each test name says what goes wrong; where the code has a
 * switch for the mistake, the test shows the wrong result and then the right one.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static final CacheNode.Config STANDARD = CacheNode.Config.standard();

    private static World oneNode(CacheNode.Config node) {
        World w = new World(1, 2, node, World.immediate());
        w.warm(4, "shoes", "bags");
        return w;
    }

    @Test
    void bugAnAppThatDiesAfterTheCommitLeavesOldDataUntilTheTtl() {
        World w = oneNode(STANDARD);
        CrashPlan afterCommit = CrashPlan.atStep(2);
        try {
            w.app.write("p1", null, "v2", true, afterCommit);
        } catch (SimulatedCrash dead) {
            assertEquals("crashed at COMMITTED", dead.getMessage());
        }
        assertEquals("v1", w.app.read("item:p1").value(), "nobody is left to delete the key");
        w.settle();
        assertEquals("v2", w.app.read("item:p1").value(), "fix: the log knows about the commit");
    }

    private static int staleAfterCrashInTheMiddle(SavePoint point) {
        World w = new World(1, 2, STANDARD, World.immediate().saving(0, point));
        w.warm(6, "shoes");
        w.startInvalidator(CrashPlan.atStep(9));
        for (int i = 1; i <= 6; i++) {
            w.put("p" + i, null, "v2");
        }
        assertTrue(w.settleOrCrash());
        w.startInvalidator(CrashPlan.none());
        w.settle();
        return w.staleKeys().size();
    }

    @Test
    void bugSavingThePositionBeforeTheDeletesAreAcknowledgedLosesThem() {
        assertTrue(staleAfterCrashInTheMiddle(SavePoint.BEFORE_SEND) > 0);
        assertEquals(0, staleAfterCrashInTheMiddle(SavePoint.AFTER_ACK), "fix: save after the acknowledgement");
    }

    @Test
    void bugMappingOnlyTheNewRowForgetsTheListTheItemLeft() {
        World w = oneNode(STANDARD);
        w.invalidator = new Invalidator(w.db, w.cluster, w.store, World.immediate(), CrashPlan.none(),
                c -> Set.of(CacheKeys.item(c.after().id()), CacheKeys.category(c.after().category())));
        w.put("p1", "bags", "v2");
        w.settle();
        assertEquals(List.of("category:shoes"), w.staleKeys(), "shoes still lists p1");
        World fixed = oneNode(STANDARD);
        fixed.put("p1", "bags", "v2");
        fixed.settle();
        assertEquals(List.of(), fixed.staleKeys(), "fix: use the row before and the row after");
    }

    @Test
    void bugALateDeleteWithALowerVersionMustNotLowerTheTombstone() {
        World w = oneNode(STANDARD);
        CacheNode node = w.cluster.node("cache-1");
        node.delete(new Delete("k", 20), 0);
        node.delete(new Delete("k", 10), 0);
        assertFalse(node.fill("k", "read at 15, without change 20", 15, 0));
        assertTrue(node.fill("k", "read at 20", 20, 0));
    }

    @Test
    void bugARepeatedDeleteThrowsAwayTheFreshEntry() {
        for (boolean versioned : new boolean[] {false, true}) {
            World w = oneNode(versioned ? STANDARD : STANDARD.withoutVersions());
            Delete delete = new Delete("item:p1", w.put("p1", null, "v2").version());
            CacheNode node = w.cluster.node("cache-1");
            node.delete(delete, w.clock.micros());
            w.app.read("item:p1");
            node.delete(delete, w.clock.micros());
            assertEquals(versioned, node.entries().containsKey("item:p1"));
        }
    }

    private static CacheNode small(int capacity) {
        return new CacheNode("n", new CacheNode.Config(capacity, 100, 1_000_000, 1_000_000, true, true));
    }

    @Test
    void bugEvictingAnEntryForgetsItsDeleteAndLetsAnOldFillIn() {
        CacheNode n = small(1);
        n.fill("k", "read at 8", 8, 0);
        n.delete(new Delete("k", 7), 0); // already in the entry, so no tombstone is made
        n.fill("other", "v", 8, 0); // evicts k
        assertFalse(n.fill("k", "read at 6, without change 7", 6, 0), "fix: the floor remembers 7");
        assertTrue(n.fill("k", "read at 7", 7, 0));
    }

    @Test
    void bugAnExpiredEntryForgetsItsDeleteToo() {
        CacheNode n = small(10);
        n.fill("k", "read at 8", 8, 0);
        n.delete(new Delete("k", 7), 0);
        n.get("k", 2_000_000);
        assertFalse(n.fill("k", "read at 6", 6, 2_000_000));
    }

    @Test
    void bugAFillOverATombstoneMustKeepTheVersionOfTheDelete() {
        CacheNode n = small(1);
        n.delete(new Delete("k", 7), 0);
        n.fill("k", "read at 8", 8, 0);
        n.fill("other", "v", 8, 0);
        assertFalse(n.fill("k", "read at 6", 6, 0));
    }

    @Test
    void bugALateOldDeleteMakesATombstoneThatHidesTheFloor() {
        // Found by RandomFaultsTest. The node forgot that k was deleted at 9, then an app server's
        // slow delete for 5 arrives. Its tombstone must not let in a fill that was read at 7.
        CacheNode n = small(10);
        n.delete(new Delete("k", 9), 0);
        n.delete(new Delete("other", 1), 1_000_000); // the tombstone of k expires
        n.delete(new Delete("k", 5), 1_000_001);
        assertFalse(n.fill("k", "read at 7, without change 9", 7, 1_000_002));
        assertTrue(n.fill("k", "read at 9", 9, 1_000_002));
    }

    @Test
    void bugARestartedNodeTakesAFillFromBeforeADeleteItForgot() {
        World w = oneNode(STANDARD);
        CacheNode node = w.cluster.node("cache-1");
        Snapshot old = w.db.read("item:p1");
        w.put("p1", null, "v2");
        w.settle();
        node.restart(); // the tombstone of the delete is gone
        assertEquals(0, node.entries().size());
        w.settle();
        assertTrue(node.isOpen());
        assertFalse(node.fill("item:p1", old.value(), old.version(), w.clock.micros()),
                "fix: the invalidator opens it with the last version it has read");
        assertEquals("v2", w.app.read("item:p1").value());
    }

    @Test
    void bugTheLastVersionMustSurviveARestartOfTheInvalidatorToo() {
        World w = oneNode(STANDARD);
        CacheNode node = w.cluster.node("cache-1");
        Snapshot old = w.db.read("item:p1");
        w.put("p1", null, "v2");
        w.settle();
        node.restart();
        w.startInvalidator(CrashPlan.none()); // has nothing new to read, so it knows versions only from the store
        w.settle();
        assertFalse(node.fill("item:p1", old.value(), old.version(), w.clock.micros()));
    }

    private static String firstReadAfterACut(CacheNode.Config config) {
        World w = oneNode(config);
        CacheNode node = w.cluster.node("cache-1");
        node.cut();
        w.put("p1", null, "v2");
        w.settle();
        node.heal();
        return w.app.read("item:p1").value();
    }

    @Test
    void bugANodeThatServesBeforeItGotItsHintsGivesOldValues() {
        assertEquals("v1", firstReadAfterACut(STANDARD.withoutGate()));
        assertEquals("v2", firstReadAfterACut(STANDARD), "fix: closed until the invalidator opens it");
    }

    @Test
    void bugOpeningANodeBeforeTheReplayIsDoneWhenTheInvalidatorCrashedToo() {
        World w = oneNode(STANDARD);
        CacheNode node = w.cluster.node("cache-1");
        node.cut();
        w.put("p1", null, "v2");
        // The invalidator dies before it can save the hint. Its successor finds no hint at all.
        w.startInvalidator(CrashPlan.atStep(1));
        assertTrue(w.settleOrCrash());
        node.heal();
        w.startInvalidator(CrashPlan.none());
        assertEquals(Map.of(), w.store.load().hints());
        assertEquals("v2", w.app.read("item:p1").value(), "still closed, so the database answers");
        w.settle();
        assertTrue(node.isOpen());
        assertEquals(List.of(), w.staleKeys());
    }

    @Test
    void bugThePositionMovesPastADeadNodesDeletesOnlyTogetherWithItsHints() {
        World w = oneNode(STANDARD);
        w.cluster.node("cache-1").cut();
        Change change = w.put("p1", null, "v2");
        w.settle();
        Checkpoint saved = w.store.load();
        assertEquals(change.position() + 1, saved.positions().get(change.partition()));
        assertEquals(Map.of("cache-1", Map.of("item:p1", change.version(), "category:shoes", change.version())),
                saved.hints());
    }

    private static World truncatedDuringDowntime() {
        World w = oneNode(STANDARD);
        w.put("p1", null, "v2");
        for (int p = 0; p < 2; p++) {
            w.db.log(p).truncateBefore(w.db.log(p).next());
        }
        return w;
    }

    @Test
    void bugJumpingOverRemovedLogRecordsWithoutAFlushKeepsOldEntries() {
        World w = truncatedDuringDowntime();
        assertEquals(2, w.staleKeys().size());
        w.settle();
        assertEquals(List.of(), w.staleKeys());
        assertEquals(1, w.invalidator.stats().truncations(), "only one partition had lost the position");
        w.startInvalidator(CrashPlan.none());
        w.settle();
        assertEquals(0, w.invalidator.stats().truncations(), "the new position is saved");
    }

    @Test
    void bugTheLagOfAStoppedInvalidatorMustNotFailWhenTheLogIsCut() {
        World w = truncatedDuringDowntime();
        assertEquals(1, w.invalidator.lag(w.clock.micros()).records());
        assertEquals(0, w.invalidator.lag(w.clock.micros()).ageMicros(), "the record is gone, its age is unknown");
    }

    private static int staleAfterTooManyHints(Overflow overflow) {
        World w = new World(1, 2, STANDARD, World.immediate().hinting(3, overflow));
        w.warm(10, "shoes");
        w.cluster.node("cache-1").cut();
        for (int i = 1; i <= 10; i++) {
            w.put("p" + i, null, "v2");
        }
        w.settle();
        assertEquals(0, w.invalidator.stats().hints(), "the memory for hints is given back");
        w.cluster.node("cache-1").heal();
        w.settle();
        return w.staleKeys().size();
    }

    @Test
    void bugDroppingHintsWithoutAFlushLeavesOldEntriesUntilTheTtl() {
        assertEquals(11, staleAfterTooManyHints(Overflow.WAIT_FOR_TTL));
        assertEquals(0, staleAfterTooManyHints(Overflow.FLUSH_NODE));
    }

    @Test
    void bugDroppingHintsMustFlushUpToTheNewestOfThemAndNotOnlyToTheLastOneRead() {
        World w = new World(1, 2, STANDARD, World.immediate().hinting(3, Overflow.FLUSH_NODE));
        w.warm(10, "shoes");
        // p3 is in log partition 1 and p1 in partition 0, which is read first.
        Change early = w.put("p3", null, "v2");
        w.cluster.node("cache-1").delete(new Delete("item:p1", early.version()), w.clock.micros());
        w.app.read("item:p1"); // cached again, read at the version of the first change
        Change late = w.put("p1", "bags", "v2");
        w.cluster.node("cache-1").cut();
        assertTrue(late.partition() < early.partition() && late.version() > early.version());
        // Three hints for p1 fit. The first one for p3 is too many, and its version is lower.
        w.settle();
        assertEquals(Map.of("cache-1", late.version()), w.store.load().flushes());
        w.cluster.node("cache-1").heal();
        w.settle();
        assertEquals(List.of(), w.staleKeys());
        assertEquals("v2", w.app.read("item:p1").value());
    }

    /**
     * Runs one round on another thread and cuts the node after that round has seen that it answers. The round
     * asks the log for its end right after that question, so holding the log's lock stops it in between.
     */
    private static void pumpAndCutInTheMiddle(World w) throws InterruptedException {
        AtomicReference<RuntimeException> died = new AtomicReference<>();
        Thread round = new Thread(() -> {
            try {
                w.invalidator.pump(w.clock.micros());
            } catch (RuntimeException e) {
                died.set(e);
            }
        });
        CommitLog log = w.db.log(0);
        synchronized (log) {
            round.start();
            while (!isWaitingFor(round, log)) {
                Thread.onSpinWait();
            }
            w.cluster.node("cache-1").cut();
        }
        round.join();
        assertNull(died.get(), "the round must survive a node that goes away in the middle of it");
    }

    private static boolean isWaitingFor(Thread thread, Object lock) {
        ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.threadId());
        return info != null && info.getLockInfo() != null
                && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(lock);
    }

    @Test
    void bugANodeThatIsCutAgainWhileItIsWelcomedBackMustNotKillTheInvalidator() throws Exception {
        for (int maxHints : new int[] {0, 100}) { // the flush fails, or the last step, the opening
            World w = new World(1, 2, STANDARD, World.immediate().hinting(maxHints, Overflow.FLUSH_NODE));
            w.warm(4, "shoes");
            CacheNode node = w.cluster.node("cache-1");
            node.cut();
            if (maxHints == 0) {
                w.put("p1", null, "v2");
                w.settle();
            }
            node.heal();
            pumpAndCutInTheMiddle(w);
            w.put("p2", null, "v2");
            w.settle();
            assertFalse(node.isOpen());
            node.heal();
            w.settle();
            assertTrue(node.isOpen());
            assertEquals(List.of(), w.staleKeys());
        }
    }

    @Test
    void bugANodeThatComesBackTwiceMustAlsoCatchUpWithWhatItMissedTheSecondTime() {
        World w = new World(1, 1, STANDARD, World.immediate().reading(1, 0));
        w.warm(3, "shoes");
        CacheNode node = w.cluster.node("cache-1");
        w.put("p1", null, "v2");
        w.put("p2", null, "v2");
        node.cut();
        node.heal();
        w.invalidator.pump(w.clock.micros()); // one of two records; the node stays closed
        node.cut();
        w.put("p3", null, "v2");
        node.heal(); // so fast that the invalidator never saw the second cut
        while (!node.isOpen()) {
            w.invalidator.pump(w.clock.micros());
        }
        assertEquals("v2", w.app.read("item:p3").value(), "the change is older than the last return");
        assertEquals(List.of(), w.staleKeys());
    }

    @Test
    void bugAnInvalidatorThatFailsForAnUnknownReasonMustNotCountAsRunning() {
        List<String> events = new ArrayList<>();
        // A negative batch size is a mistake that nobody planned for: the first packet throws.
        CatalogService.Config broken = new CatalogService.Config(1, 1, STANDARD, World.immediate().batching(-1, 0),
                Latency.none());
        try (CatalogService s = new CatalogService(broken, new VirtualClock(), micros -> { }, events::add)) {
            s.write("p1", null, "v1", false);
            assertFalse(s.drain());
            assertFalse(s.isInvalidatorRunning());
            assertTrue(s.metrics().contains("\ninvalidator_up 0\n"));
            assertTrue(events.getLast().contains("invalidator failed: java.lang.IllegalArgumentException"),
                    events::toString);
        }
    }

    @Test
    void bugTheLagMustNotFailWhenTheLogIsCutWhileItIsRead() throws Exception {
        World w = new World(1, 1, STANDARD, World.immediate());
        CommitLog log = w.db.log(0);
        Thread writer = new Thread(() -> {
            for (int i = 0; i < 100_000; i++) {
                w.db.put("p1", null, "v");
                log.truncateBefore(log.next() - 1);
            }
        });
        writer.start();
        while (writer.isAlive()) {
            LogLag.of(w.db, List.of(0L), w.clock.micros());
        }
        writer.join();
        assertEquals(100_000, LogLag.of(w.db, List.of(0L), w.clock.micros()).records());
    }

    @Test
    void bugTheServiceMustNotKeepItsLogForEver() {
        CatalogService.Config config = new CatalogService.Config(1, 1, STANDARD, World.immediate(), Latency.none());
        List<String> events = new ArrayList<>();
        try (CatalogService s = new CatalogService(config, new VirtualClock(), micros -> { }, events::add)) {
            s.write("p1", null, "v0", true);
            s.write("p2", null, "v0", true);
            s.read("item:p2");
            assertTrue(s.drain());
            s.stopInvalidator();
            for (int i = 1; i <= CatalogService.LOG_RETENTION; i++) {
                s.write("p1", null, "v" + i, true);
            }
            s.startInvalidator(0);
            assertTrue(s.drain());
            assertTrue(s.metrics().contains("\ninvalidator_log_truncations_total 0\n"), "exactly the limit is kept");
            s.stopInvalidator();
            for (int i = 0; i < CatalogService.LOG_RETENTION; i++) {
                s.write("p1", null, "w" + i, true);
            }
            s.remove("p2", false);
            s.startInvalidator(0);
            assertTrue(s.drain());
            assertTrue(s.metrics().contains("\ninvalidator_log_truncations_total 1\n"), "one record too many");
            assertEquals(List.of(), s.check().get("staleKeys"), "and the flush removes what nobody can name");
        }
    }
}
