package integration;

import datastructures.hashtable.ChainingHashTable;
import datastructures.hashtable.Entry;
import datastructures.hashtable.LinearProbingHashTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Both hash tables agree with {@link HashMap} and with each other on random operations, including
 * negative keys and long collision chains, and their capacities stay identical (the contract's
 * load-factor policy makes capacity depend only on the largest number of live keys so far).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresHashTableMapTest {

    @Test
    @DisplayName("chaining == linear probing == HashMap on seeded random operations")
    void agreeWithHashMap() {
        Random random = new Random(808);
        ChainingHashTable<Integer, Integer> chaining = new ChainingHashTable<>();
        LinearProbingHashTable<Integer, Integer> probing = new LinearProbingHashTable<>();
        Map<Integer, Integer> map = new HashMap<>();
        for (int step = 0; step < 20_000; step++) {
            // Multiples of 8 collide at small capacities; mix in negatives.
            int key = random.nextBoolean() ? 8 * (random.nextInt(40) - 20) : random.nextInt(400) - 200;
            switch (random.nextInt(4)) {
                case 0, 1 -> {
                    boolean isNew = !map.containsKey(key);
                    map.put(key, step);
                    assertEquals(isNew, chaining.put(key, step));
                    assertEquals(isNew, probing.put(key, step));
                }
                case 2 -> {
                    boolean present = map.remove(key) != null;
                    assertEquals(present, chaining.remove(key));
                    assertEquals(present, probing.remove(key));
                }
                default -> {
                    if (map.containsKey(key)) {
                        assertEquals(map.get(key), chaining.get(key));
                        assertEquals(map.get(key), probing.get(key));
                    } else {
                        assertThrows(NoSuchElementException.class, () -> chaining.get(key));
                        assertThrows(NoSuchElementException.class, () -> probing.get(key));
                    }
                }
            }
            assertEquals(chaining.capacity(), probing.capacity());
            assertEquals(map.size(), chaining.size());
            assertEquals(map.size(), probing.size());
        }
        List<Entry<Integer, Integer>> expected = new ArrayList<>();
        new TreeMap<>(map).forEach((k, v) -> expected.add(new Entry<>(k, v)));
        assertEquals(expected, chaining.items());
        assertEquals(expected, probing.items());
    }
}
