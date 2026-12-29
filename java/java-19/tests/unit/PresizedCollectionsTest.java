package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java19.collectionsizing.PresizedCollections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PresizedCollections}: the Java 19 sizing factories and the arithmetic
 * that explains why they exist.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PresizedCollectionsTest {

    @Test
    void capacityForLeavesRoomForTheExpectedEntries() {
        for (int expected = 0; expected <= 1000; expected++) {
            int capacity = PresizedCollections.capacityFor(expected);
            assertTrue(PresizedCollections.threshold(capacity) >= expected, "expected " + expected);
        }
    }

    @Test
    void constructorCapacityIsNotAnEntryCount() {
        // new HashMap<>(100): 128 buckets, resize after 96 entries.
        assertEquals(128, PresizedCollections.tableSizeFor(100));
        assertEquals(96, PresizedCollections.threshold(128));
        assertEquals(256, PresizedCollections.capacityFor(100));
    }

    @Test
    void tableSizeForRoundsUpToPowersOfTwo() {
        assertEquals(1, PresizedCollections.tableSizeFor(0));
        assertEquals(1, PresizedCollections.tableSizeFor(1));
        assertEquals(16, PresizedCollections.tableSizeFor(9));
        assertEquals(16, PresizedCollections.tableSizeFor(16));
    }

    /** HashMap never uses more than 2^30 buckets; the next power of two would not fit an int. */
    @Test
    void tableSizeStopsAtTheLargestTable() {
        assertEquals(1 << 30, PresizedCollections.tableSizeFor((1 << 30) + 1));
        assertEquals(1 << 30, PresizedCollections.capacityFor(Integer.MAX_VALUE));
    }

    @Test
    void negativeExpectedSizeIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> PresizedCollections.capacityFor(-1));
        assertThrows(IllegalArgumentException.class, () -> HashMap.newHashMap(-1));
        assertThrows(IllegalArgumentException.class, () -> HashSet.newHashSet(-5));
    }

    @Test
    void factoriesReturnTheRightTypes() {
        assertEquals(HashMap.class, HashMap.newHashMap(4).getClass());
        assertEquals(LinkedHashMap.class, LinkedHashMap.newLinkedHashMap(4).getClass());
        assertEquals(WeakHashMap.class, WeakHashMap.newWeakHashMap(4).getClass());
    }

    @Test
    void wordCountsCountsEveryWord() {
        Map<String, Integer> counts = PresizedCollections.wordCounts(List.of("a", "b", "a", "a"));
        assertEquals(Map.of("a", 3, "b", 1), counts);
    }

    @Test
    void wordCountsOfNothingIsEmpty() {
        assertTrue(PresizedCollections.wordCounts(List.of()).isEmpty());
    }

    @Test
    void distinctInOrderKeepsFirstOccurrenceOrder() {
        assertEquals(List.of("c", "a", "b"), List.copyOf(PresizedCollections.distinctInOrder(List.of("c", "a", "c", "b", "a"))));
    }

    @Test
    void presizedMapStillGrowsBeyondTheExpectation() {
        Map<Integer, Integer> map = HashMap.newHashMap(1);
        for (int i = 0; i < 1000; i++) {
            map.put(i, i);
        }
        assertEquals(1000, map.size());
    }
}
