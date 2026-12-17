package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.cache.CacheCluster;
import com.tutorials.writepolicies.cache.HashRing;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Consistent hashing: balance with virtual nodes, minimal movement on node loss, replicas
 * on distinct nodes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HashRingTest {

    private static HashRing ring(int nodes, int vnodes) {
        HashRing r = new HashRing(vnodes);
        for (int i = 1; i <= nodes; i++) {
            r.add("cache-" + i);
        }
        return r;
    }

    private static double largestOverAverage(HashRing r, int keys) {
        Map<String, Integer> count = new HashMap<>();
        for (int i = 0; i < keys; i++) {
            count.merge(r.owner("item-" + i), 1, Integer::sum);
        }
        int max = count.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        return max / (keys / (double) r.nodes().size());
    }

    @Test
    void ownershipIsDeterministic() {
        assertEquals(ring(4, 100).owner("item-42"), ring(4, 100).owner("item-42"));
    }

    @Test
    void oneHundredVirtualNodesBalanceWithinTenPercent() {
        assertTrue(largestOverAverage(ring(4, 100), 10_000) < 1.10);
        assertTrue(largestOverAverage(ring(4, 1), 10_000) > 1.3, "one point per node is badly unbalanced");
    }

    @Test
    void removingANodeMovesOnlyItsOwnKeys() {
        HashRing r = ring(4, 100);
        Map<String, String> before = new HashMap<>();
        for (int i = 0; i < 10_000; i++) {
            before.put("item-" + i, r.owner("item-" + i));
        }
        r.remove("cache-2");
        int moved = 0;
        for (Map.Entry<String, String> e : before.entrySet()) {
            String now = r.owner(e.getKey());
            if (!now.equals(e.getValue())) {
                moved++;
                assertEquals("cache-2", e.getValue(), "only keys of the lost node move");
            }
        }
        assertTrue(moved > 2_000 && moved < 3_000, "about a quarter of the keys move: " + moved);
        r.add("cache-2");
        for (Map.Entry<String, String> e : before.entrySet()) {
            assertEquals(e.getValue(), r.owner(e.getKey()), "adding it back restores every owner");
        }
    }

    @Test
    void walkReturnsDistinctNodesStartingWithTheOwner() {
        HashRing r = ring(3, 100);
        List<String> walk = r.walk("item-7", 3);
        assertEquals(r.owner("item-7"), walk.get(0));
        assertEquals(3, new HashSet<>(walk).size());
    }

    @Test
    void theReplicaOfAKeyIsOnAnotherNode() {
        CacheCluster c = CacheCluster.of(3, 100, 100);
        for (int i = 0; i < 100; i++) {
            assertNotEquals(c.owner("item-" + i).id(), c.replica("item-" + i).id());
        }
    }
}
