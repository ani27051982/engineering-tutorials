package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.cache.CacheCluster;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.cache.CacheNode.DeleteResult;
import com.tutorials.changelog.cache.CacheUnavailableException;
import com.tutorials.changelog.cache.Delete;
import com.tutorials.changelog.cache.HashRing;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One cache node: the version rule, what it remembers and forgets, and its way back after a cut.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CacheNodeTest {

    private static final long TTL = 1_000;
    private static final long TOMBSTONE_TTL = 100;

    private static CacheNode node(int capacity, int maxTombstones) {
        return new CacheNode("n", new CacheNode.Config(capacity, maxTombstones, TTL, TOMBSTONE_TTL, true, true));
    }

    @Test
    void aFillIsReadUntilItsTtlEnds() {
        CacheNode n = node(10, 10);
        assertNull(n.get("k", 0));
        assertTrue(n.fill("k", "v", 5, 0));
        assertEquals("v", n.get("k", TTL - 1).value());
        assertNull(n.get("k", TTL));
        assertEquals(new CacheNode.Stats(1, 2, 1, 0, 0, 0, 0), n.stats());
        assertEquals("n", n.id());
    }

    @Test
    void theLeastRecentlyUsedEntryGoesFirst() {
        CacheNode n = node(2, 10);
        n.fill("a", "v", 1, 0);
        n.fill("b", "v", 1, 0);
        n.get("a", 1);
        n.fill("c", "v", 1, 2);
        assertEquals(Set.of("a", "c"), n.entries().keySet());
    }

    @Test
    void aDeleteRemovesOlderEntriesAndLeavesNewerOnes() {
        CacheNode n = node(10, 10);
        n.fill("old", "v", 4, 0);
        n.fill("same", "v", 5, 0);
        n.fill("new", "v", 6, 0);
        assertEquals(DeleteResult.REMOVED, n.delete(new Delete("old", 5), 1));
        assertEquals(DeleteResult.KEPT_NEWER, n.delete(new Delete("same", 5), 1));
        assertEquals(DeleteResult.KEPT_NEWER, n.delete(new Delete("new", 5), 1));
        assertEquals(DeleteResult.NOT_CACHED, n.delete(new Delete("none", 5), 1));
        assertEquals(Set.of("same", "new"), n.entries().keySet());
        assertEquals(4, n.stats().deletes());
    }

    @Test
    void aFillOlderThanTheTombstoneIsRefusedAndANewerOneReplacesIt() {
        CacheNode n = node(10, 10);
        n.delete(new Delete("k", 5), 0);
        assertFalse(n.fill("k", "old", 4, 1));
        assertNull(n.get("k", 1));
        assertTrue(n.fill("k", "new", 5, 2), "read at version 5 means that change 5 is in it");
        assertEquals(0, n.tombstones());
        assertEquals(1, n.stats().refusedFills());
    }

    @Test
    void anOlderFillDoesNotReplaceANewerEntry() {
        CacheNode n = node(10, 10);
        n.fill("k", "new", 7, 0);
        assertFalse(n.fill("k", "old", 6, 1));
        assertEquals("new", n.get("k", 2).value());
    }

    @Test
    void anExpiredTombstoneLeavesItsVersionInTheFloor() {
        CacheNode n = node(10, 10);
        n.delete(new Delete("k", 5), 0);
        assertFalse(n.fill("k", "old", 4, TOMBSTONE_TTL));
        assertEquals(0, n.tombstones(), "the tombstone is gone");
        assertEquals(5, n.floor(), "but not what it knew");
        assertTrue(n.fill("k", "new", 5, TOMBSTONE_TTL));
    }

    @Test
    void tooManyTombstonesDropTheOldest() {
        CacheNode n = node(10, 2);
        n.delete(new Delete("a", 1), 0);
        n.delete(new Delete("b", 2), 1);
        n.delete(new Delete("a", 3), 2);
        n.delete(new Delete("c", 4), 3);
        assertEquals(2, n.tombstones());
        assertEquals(2, n.floor(), "b was the oldest, because a was deleted again");
        assertTrue(n.fill("b", "v", 2, 4));
        assertFalse(n.fill("a", "v", 2, 4));
    }

    @Test
    void aFlushRemovesWhatWasReadBeforeAVersion() {
        CacheNode n = node(10, 10);
        n.fill("a", "v", 1, 0);
        n.fill("b", "v", 5, 0);
        assertEquals(1, n.flushOlderThan(5));
        assertEquals(Set.of("b"), n.entries().keySet());
        assertFalse(n.fill("a", "v", 4, 1), "a slow fill from before the flush");
        assertTrue(n.fill("a", "v", 5, 1));
    }

    @Test
    void aCutNodeAnswersNothing() {
        CacheNode n = node(10, 10);
        n.fill("k", "v", 1, 0);
        n.cut();
        assertFalse(n.isReachable());
        CacheUnavailableException e = assertThrows(CacheUnavailableException.class, () -> n.get("k", 1));
        assertEquals("n does not answer", e.getMessage());
        assertThrows(CacheUnavailableException.class, () -> n.fill("k", "v", 1, 1));
        assertThrows(CacheUnavailableException.class, () -> n.delete(new Delete("k", 2), 1));
        assertThrows(CacheUnavailableException.class, () -> n.flushOlderThan(2));
        assertThrows(CacheUnavailableException.class, () -> n.open(2));
    }

    @Test
    void aHealedNodeTakesDeletesButServesOnlyAfterItWasOpened() {
        CacheNode n = node(10, 10);
        n.fill("k", "v", 1, 0);
        n.fill("other", "v", 1, 0);
        n.cut();
        n.heal();
        assertTrue(n.isReachable());
        assertFalse(n.isOpen());
        CacheUnavailableException e = assertThrows(CacheUnavailableException.class, () -> n.get("k", 1));
        assertEquals("n is catching up on deletes", e.getMessage());
        assertEquals(DeleteResult.REMOVED, n.delete(new Delete("k", 2), 1));
        n.open(2);
        assertNull(n.get("k", 2));
        assertNotNull(n.get("other", 2), "what did not change is still warm");
    }

    @Test
    void withoutTheGateItServesAtOnceAndWithoutVersionsItTakesAnyFill() {
        CacheNode.Config standard = CacheNode.Config.standard();
        CacheNode ungated = new CacheNode("n", standard.withoutGate());
        ungated.fill("k", "v", 1, 0);
        ungated.cut();
        ungated.heal();
        assertEquals("v", ungated.get("k", 1).value());

        CacheNode plain = new CacheNode("n", standard.withoutVersions());
        plain.fill("k", "new", 9, 0);
        assertEquals(DeleteResult.REMOVED, plain.delete(new Delete("k", 5), 1), "it removes a newer entry");
        assertEquals(DeleteResult.NOT_CACHED, plain.delete(new Delete("k", 5), 1));
        assertTrue(plain.fill("k", "old", 1, 2), "and takes an older value");
    }

    @Test
    void theRingUsesAllNodesEvenlyAndAlwaysAnswersTheSame() {
        HashRing ring = new HashRing(List.of("a", "b", "c", "d"));
        Map<String, Integer> keys = new HashMap<>();
        for (int i = 0; i < 10_000; i++) {
            keys.merge(ring.owner("item:p" + i), 1, Integer::sum);
        }
        assertEquals(4, keys.size());
        keys.forEach((node, n) -> assertTrue(n > 1_900 && n < 3_200, node + " has " + n));
        assertEquals(ring.owner("x"), new HashRing(List.of("a", "b", "c", "d")).owner("x"));
        assertEquals("only", new HashRing(List.of("only")).owner("anything"));
    }

    @Test
    void theClusterFindsNodesAndAddsUpTheirCounters() {
        CacheCluster cluster = new CacheCluster(3, CacheNode.Config.standard());
        for (int i = 0; i < 30; i++) {
            CacheNode owner = cluster.owner("k" + i);
            owner.get("k" + i, 0);
            owner.fill("k" + i, "v", 1, 0);
            owner.get("k" + i, 0);
            owner.fill("k" + i, "v", 0, 0);
            owner.delete(new Delete("k" + i, i % 3), 0);
            owner.delete(new Delete("z" + i, 1), 0);
        }
        assertEquals(new CacheNode.Stats(30, 30, 30, 30, 10, 20, 30), cluster.stats());
        assertEquals("cache-2", cluster.node("cache-2").id());
        assertEquals(3, cluster.nodes().size());
        assertThrows(NoSuchElementException.class, () -> cluster.node("cache-4"));
    }
}
