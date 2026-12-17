package unit.datastructures.hashtable;

import datastructures.hashtable.LinearProbingHashTable;
import datastructures.hashtable.Entry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link LinearProbingHashTable}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LinearProbingHashTableTest {

    @Test
    void emptyTable() {
        LinearProbingHashTable<Integer, String> t = new LinearProbingHashTable<>();
        assertTrue(t.isEmpty());
        assertEquals(8, t.capacity());
        assertThrows(NoSuchElementException.class, () -> t.get(1));
        assertFalse(t.contains(1));
        assertFalse(t.remove(1));
        assertEquals(List.of(), t.keys());
        assertEquals(List.of(), t.items());
    }

    @Test
    @DisplayName("put returns true for a new key and false for an update")
    void putGetUpdate() {
        LinearProbingHashTable<Integer, String> t = new LinearProbingHashTable<>();
        assertTrue(t.put(1, "one"));
        assertTrue(t.put(9, "nine")); // same bucket as 1
        assertFalse(t.put(1, "uno"));
        assertEquals("uno", t.get(1));
        assertEquals("nine", t.get(9));
        assertEquals(2, t.size());
        assertEquals(List.of(new Entry<>(1, "uno"), new Entry<>(9, "nine")), t.items());
    }

    @Test
    @DisplayName("colliding and negative keys: 1, 9, 17 and -7 share bucket 1")
    void collisions() {
        LinearProbingHashTable<Integer, Integer> t = new LinearProbingHashTable<>();
        for (int k : new int[] {17, -7, 9, 1}) {
            t.put(k, k * 10);
        }
        assertEquals(List.of(-7, 1, 9, 17), t.keys());
        assertTrue(t.remove(9));
        assertEquals(170, t.get(17));
        assertEquals(-70, t.get(-7));
        assertFalse(t.contains(9));
        assertThrows(NoSuchElementException.class, () -> t.get(9));
    }

    @Test
    @DisplayName("capacity doubles when the 7th key would pass load 3/4 of 8")
    void growth() {
        LinearProbingHashTable<Integer, Integer> t = new LinearProbingHashTable<>();
        for (int k = 0; k < 6; k++) {
            t.put(k, k);
        }
        assertEquals(8, t.capacity());
        t.put(6, 6);
        assertEquals(16, t.capacity());
        for (int k = 0; k <= 6; k++) {
            assertEquals(k, t.get(k)); // every entry was re-bucketed correctly
        }
        for (int k = 0; k <= 6; k++) {
            t.remove(k);
        }
        assertEquals(16, t.capacity()); // never shrinks
        assertTrue(t.isEmpty());
    }

    @Test
    @DisplayName("random operations agree with java.util.HashMap")
    void matchesHashMap() {
        Random random = new Random(11);
        LinearProbingHashTable<Integer, Integer> t = new LinearProbingHashTable<>();
        Map<Integer, Integer> model = new HashMap<>();
        for (int step = 0; step < 5000; step++) {
            int key = random.nextInt(200) - 100;
            switch (random.nextInt(3)) {
                case 0 -> assertEquals(model.put(key, step) == null, t.put(key, step));
                case 1 -> assertEquals(model.remove(key) != null, t.remove(key));
                default -> assertEquals(model.containsKey(key), t.contains(key));
            }
            assertEquals(model.size(), t.size());
        }
        TreeMap<Integer, Integer> sorted = new TreeMap<>(model);
        assertEquals(List.copyOf(sorted.keySet()), t.keys());
        for (Entry<Integer, Integer> e : t.items()) {
            assertEquals(sorted.get(e.key()), e.value());
        }
    }

    @Test
    @DisplayName("a removed slot is reused and tombstone churn never fills the table")
    void tombstones() {
        LinearProbingHashTable<Integer, Integer> t = new LinearProbingHashTable<>();
        t.put(1, 1);
        t.put(9, 9);
        t.remove(1);
        assertTrue(t.put(17, 17)); // takes the tombstone left by 1
        assertEquals(List.of(9, 17), t.keys());
        for (int k = 100; k < 400; k++) {
            t.put(k, k);
            t.remove(k);
            assertTrue(4 * t.emptySlots() >= t.capacity());
        }
        assertEquals(8, t.capacity());
        assertEquals(2, t.size());
    }
}
