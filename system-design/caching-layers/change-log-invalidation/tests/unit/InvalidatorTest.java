package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.cache.Delete;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.examples.World;
import com.tutorials.changelog.invalidation.Invalidator;
import com.tutorials.changelog.invalidation.Invalidator.Overflow;
import com.tutorials.changelog.invalidation.Invalidator.SavePoint;
import com.tutorials.changelog.invalidation.LogLag;
import com.tutorials.changelog.invalidation.Packet;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.SimulatedCrash;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The invalidator step by step: queues, packets, positions, hints, flushes and the way back of a
 * cache node.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InvalidatorTest {

    private static final Invalidator.Config BATCHED = Invalidator.Config.standard().batching(3, 5_000)
            .saving(0, SavePoint.AFTER_ACK);

    private static World oneNode(Invalidator.Config config) {
        return new World(1, 1, CacheNode.Config.standard(), config);
    }

    private static List<Packet> pollAndTake(World w) {
        w.invalidator.poll(w.clock.micros());
        return w.invalidator.due(w.clock.micros());
    }

    @Test
    void aPacketLeavesWhenItIsFullOrOldEnough() {
        World w = oneNode(BATCHED);
        w.put("a", "x", "v");
        assertEquals(List.of(), pollAndTake(w), "2 of 3 deletes, 0 ms old");
        w.clock.advance(4_999);
        assertEquals(List.of(), pollAndTake(w));
        w.clock.advance(1);
        assertEquals(List.of(new Delete("item:a", 1), new Delete("category:x", 1)), pollAndTake(w).get(0).deletes());
        w.put("b", "x", "v");
        w.put("c", "x", "v");
        assertEquals(List.of(new Delete("item:b", 2), new Delete("category:x", 3), new Delete("item:c", 3)),
                pollAndTake(w).get(0).deletes(), "full at once, and one delete for the key that changed twice");
        assertEquals(List.of(), pollAndTake(w));
        assertEquals(new Invalidator.Stats(3, 6, 2, 5, 0, 0, 0, 0), w.invalidator.stats());
    }

    @Test
    void theUsageExampleInTheReadmeEndsWithoutLag() {
        World w = new World(3, 4, CacheNode.Config.standard(), Invalidator.Config.standard());
        w.db.put("p1", "shoes", "red");
        w.invalidator.pump(w.clock.micros());
        assertEquals(1, w.invalidator.lag(w.clock.micros()).records(), "waiting for the flush delay");
        w.clock.advance(5_000);
        w.invalidator.pump(w.clock.micros());
        assertEquals(0, w.invalidator.lag(w.clock.micros()).records());
    }

    @Test
    void thePositionWaitsForTheOldestOpenDelete() {
        World w = oneNode(BATCHED.batching(2, 0));
        w.put("a", "x", "v");
        w.put("b", "y", "v");
        Packet first = pollAndTake(w).get(0);
        Packet second = w.invalidator.due(w.clock.micros()).get(0);
        w.invalidator.acknowledge(second, w.clock.micros());
        assertEquals(List.of(0L), w.invalidator.positions(), "the second record is done, the first is not");
        assertEquals(new LogLag(2, 0), w.invalidator.lag(w.clock.micros()));
        w.clock.advance(700);
        assertEquals(new LogLag(2, 700), w.invalidator.lag(w.clock.micros()));
        w.invalidator.acknowledge(first, w.clock.micros());
        assertEquals(List.of(2L), w.invalidator.positions());
        assertEquals(new LogLag(0, 0), w.invalidator.lag(w.clock.micros()));
        assertEquals(4, w.invalidator.delays().count());
        assertEquals(700, w.invalidator.delays().max());
    }

    @Test
    void thePositionIsSavedOnlyWhenItMovedAndTheIntervalIsOver() {
        World w = oneNode(BATCHED.batching(2, 0).saving(10_000, SavePoint.AFTER_ACK));
        w.put("a", "x", "v");
        w.settle();
        assertEquals(List.of(1L), w.store.load().positions());
        long saves = w.store.saves();
        w.put("b", "x", "v");
        w.settle();
        assertEquals(List.of(1L), w.store.load().positions(), "the interval is not over");
        w.clock.advance(10_000);
        w.settle();
        assertEquals(List.of(2L), w.store.load().positions());
        w.clock.advance(10_000);
        w.settle();
        assertEquals(saves + 1, w.store.saves(), "nothing moved, nothing written");
    }

    @Test
    void theLogLagHidesYoungCommits() {
        World w = oneNode(World.immediate().reading(10, 2_000));
        w.put("a", "x", "v");
        w.invalidator.pump(w.clock.micros());
        assertEquals(1, w.invalidator.lag(w.clock.micros()).records());
        w.clock.advance(2_000);
        w.invalidator.pump(w.clock.micros());
        assertEquals(0, w.invalidator.lag(w.clock.micros()).records());
    }

    @Test
    void oneRoundReadsAtMostTheLimitPerPartition() {
        World w = oneNode(World.immediate().reading(10, 0));
        for (int i = 0; i < 25; i++) {
            w.put("p" + i, "x", "v");
        }
        w.invalidator.pump(w.clock.micros());
        assertEquals(10, w.invalidator.stats().records());
        w.settle();
        assertEquals(25, w.invalidator.stats().records());
    }

    @Test
    void aDeadNodeDoesNotHoldUpTheLogAndGetsItsHintsBack() {
        World w = new World(2, 1, CacheNode.Config.standard(), World.immediate());
        w.warm(20, "x", "y");
        CacheNode node = w.ownerOfItem("p1");
        node.cut();
        w.put("p1", null, "v2");
        w.settle();
        assertEquals(1, w.invalidator.stats().failedPackets());
        assertTrue(w.store.load().hints().get(node.id()).containsKey("item:p1"), "saved with the position");
        Change again = w.put("p1", null, "v3");
        w.settle();
        assertEquals(1, w.invalidator.stats().failedPackets(), "no second packet to a dead node");
        assertEquals(again.version(), w.store.load().hints().get(node.id()).get("item:p1"), "the newest version");
        assertTrue(w.staleKeys().contains("item:p1"));
        node.heal();
        assertFalse(node.isOpen());
        w.settle();
        assertTrue(node.isOpen());
        assertEquals(List.of(), w.staleKeys());
        assertEquals(Map.of(), w.store.load().hints());
        assertEquals(0, w.invalidator.stats().hints());
    }

    @Test
    void aNodeThatFailsAgainWhileItCatchesUpKeepsItsHints() {
        World w = oneNode(World.immediate().batching(1, 0));
        w.warm(3, "x");
        CacheNode node = w.cluster.node("cache-1");
        node.cut();
        w.put("p1", null, "v2");
        w.settle();
        node.heal();
        Packet hinted = pollAndTake(w).get(0);
        assertTrue(hinted.hinted());
        assertEquals(List.of(), w.invalidator.due(w.clock.micros()), "one packet of hints at a time");
        node.cut();
        w.put("p2", null, "v2");
        w.invalidator.poll(w.clock.micros());
        w.invalidator.failed(hinted);
        assertEquals(3, w.invalidator.stats().hints(), "item:p1, category:x and now item:p2");
        w.settle();
        assertFalse(node.isOpen());
        node.heal();
        w.settle();
        assertTrue(node.isOpen());
        assertEquals(List.of(), w.staleKeys());
    }

    @Test
    void aNewerHintIsNotForgottenWhenAnOlderOneIsAcknowledged() {
        World w = oneNode(World.immediate().batching(5, 0));
        w.warm(1, "x");
        CacheNode node = w.cluster.node("cache-1");
        node.cut();
        w.put("p1", null, "v2");
        w.settle();
        node.heal();
        Packet older = pollAndTake(w).get(0);
        // The node takes the packet and is cut off again before its answer is back.
        node.cut();
        w.invalidator.failed(new Packet("cache-1", List.of(), List.of()));
        Change newer = w.put("p1", null, "v3");
        w.invalidator.poll(w.clock.micros());
        w.invalidator.acknowledge(older, w.clock.micros());
        w.invalidator.save(w.clock.micros());
        assertEquals(newer.version(), w.store.load().hints().get("cache-1").get("item:p1"));
        node.heal();
        w.settle();
        assertEquals(List.of(), w.staleKeys());
        assertEquals(0, w.invalidator.stats().hints());
    }

    @Test
    void aRestartedInvalidatorStillKnowsHintsAndFlushes() {
        for (int maxHints : new int[] {100, 1}) {
            World w = oneNode(World.immediate().hinting(maxHints, Overflow.FLUSH_NODE));
            w.warm(10, "x");
            CacheNode node = w.cluster.node("cache-1");
            node.cut();
            Change last = w.put("p1", null, "v2");
            w.settle();
            assertEquals(maxHints == 1 ? Map.of("cache-1", last.version()) : Map.of(), w.store.load().flushes());
            w.startInvalidator(CrashPlan.none());
            node.heal();
            w.settle();
            assertEquals(maxHints == 1 ? 1 : 0, w.invalidator.stats().nodeFlushes());
            assertEquals(maxHints == 1 ? 0 : 9, node.entries().size());
            assertEquals(List.of(), w.staleKeys());
        }
    }

    @Test
    void aFlushLeavesEntriesThatAreNewerThanEverythingMissed() {
        World w = oneNode(World.immediate().hinting(1, Overflow.FLUSH_NODE));
        w.warm(10, "x");
        CacheNode node = w.cluster.node("cache-1");
        node.cut();
        w.put("p1", null, "v2");
        w.settle();
        node.heal();
        node.open(0);
        node.delete(new Delete("item:p1", w.db.version()), w.clock.micros());
        w.app.read("item:p1");
        w.settle();
        assertEquals(List.of("item:p1"), List.copyOf(node.entries().keySet()));
    }

    @Test
    void aNodeOpensOnlyAfterTheLogIsSettledUpToItsReturn() {
        World w = oneNode(World.immediate().reading(1, 0));
        w.warm(5, "x");
        CacheNode node = w.cluster.node("cache-1");
        for (int i = 1; i <= 5; i++) {
            w.put("p" + i, null, "v2");
        }
        node.cut();
        node.heal();
        for (int round = 1; round <= 5; round++) {
            assertFalse(node.isOpen(), "round " + round);
            w.invalidator.pump(w.clock.micros());
        }
        assertTrue(node.isOpen());
        assertEquals(List.of(), w.staleKeys());
    }

    @Test
    void aCustomMappingDecidesWhichKeysAreDeleted() {
        World w = oneNode(World.immediate());
        w.warm(2, "x");
        Invalidator custom = new Invalidator(w.db, w.cluster, w.store, World.immediate(), CrashPlan.none(),
                change -> Set.of());
        w.put("p1", null, "v2");
        custom.pump(w.clock.micros());
        assertEquals(0, custom.stats().keys());
        assertEquals(0, custom.lag(w.clock.micros()).records(), "a change without keys is settled at once");
        assertEquals(2, w.staleKeys().size());
    }

    @Test
    void aCrashLeavesTheOldPositionInTheStore() {
        World w = oneNode(World.immediate());
        w.put("a", "x", "v");
        w.startInvalidator(CrashPlan.atStep(3));
        assertThrows(SimulatedCrash.class, () -> w.invalidator.pump(w.clock.micros()));
        assertNull(w.store.load());
    }
}
