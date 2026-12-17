package regression.datastructures;

import datastructures.hashtable.ChainingHashTable;
import datastructures.hashtable.LinearProbingHashTable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Named regression tests for the two hash tables.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class HashTableNamedBugsTest {

    /**
     * remove() that set the slot back to EMPTY split the cluster 1, 9, 17 (all bucket 1), so
     * get(17) stopped at the hole and reported 17 missing.
     */
    @Test
    void probingRemoveLeavesTombstoneNotEmpty() {
        LinearProbingHashTable<Integer, Integer> t = new LinearProbingHashTable<>();
        t.put(1, 10);
        t.put(9, 90);
        t.put(17, 170);
        assertTrue(t.remove(9));
        assertEquals(170, t.get(17));
        assertTrue(t.contains(1));
        assertFalse(t.contains(9));
    }

    /**
     * Ignoring tombstones in the load factor let insert/delete churn fill every slot with
     * entries or tombstones; a miss then probed forever. At least a quarter must stay EMPTY.
     */
    @Test
    void probingTombstonesCountTowardLoadFactor() {
        LinearProbingHashTable<Integer, Integer> t = new LinearProbingHashTable<>();
        for (int round = 0; round < 1000; round++) {
            t.put(round, round);
            if (round >= 3) {
                t.remove(round - 3); // keep 3-4 live keys, leave a trail of tombstones
            }
            assertTrue(4 * t.emptySlots() >= t.capacity(), "round " + round);
        }
        assertFalse(t.contains(-12345)); // terminates
        assertEquals(8, t.capacity()); // the live count never justified growth
    }

    /** {@code -1 % 8 == -1} in Java: used as an index it throws; floorMod gives bucket 7. */
    @Test
    void hashNegativeKeysUseFlooredModulo() {
        ChainingHashTable<Integer, Integer> chaining = new ChainingHashTable<>();
        LinearProbingHashTable<Integer, Integer> probing = new LinearProbingHashTable<>();
        for (int key : new int[] {-1, -7, -8, -9, 1, 9}) {
            chaining.put(key, key * 2);
            probing.put(key, key * 2);
        }
        assertEquals(List.of(-9, -8, -7, -1, 1, 9), chaining.keys());
        assertEquals(chaining.keys(), probing.keys());
        assertEquals(-14, chaining.get(-7));
        assertEquals(-14, probing.get(-7));
    }

    /** Updating an existing key must not count it twice or trigger a resize. */
    @Test
    void hashUpdateDoesNotGrowOrDoubleCount() {
        ChainingHashTable<Integer, Integer> chaining = new ChainingHashTable<>();
        LinearProbingHashTable<Integer, Integer> probing = new LinearProbingHashTable<>();
        for (int i = 0; i < 6; i++) {
            chaining.put(i, i);
            probing.put(i, i);
        }
        for (int round = 0; round < 50; round++) {
            assertFalse(chaining.put(3, round));
            assertFalse(probing.put(3, round));
        }
        assertEquals(6, chaining.size());
        assertEquals(6, probing.size());
        assertEquals(8, chaining.capacity());
        assertEquals(8, probing.capacity());
        assertEquals(49, probing.get(3));
    }
}
