package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java21.sequencedcollections.SequencedCollectionsExample;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.SequencedMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SequencedCollectionsExample} and the new sequenced interfaces.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SequencedCollectionsExampleTest {

    /** getFirst/getLast work the same on lists, deques, linked sets and sorted sets. */
    @Test
    void firstAndLastWorksForEverySequencedType() {
        assertEquals("a..c", SequencedCollectionsExample.firstAndLast(List.of("a", "b", "c")));
        assertEquals("1..1", SequencedCollectionsExample.firstAndLast(new LinkedHashSet<>(List.of(1))));
    }

    /** Error path: getFirst on an empty collection throws NoSuchElementException. */
    @Test
    void emptyCollectionHasNoFirst() {
        assertThrows(NoSuchElementException.class, () -> SequencedCollectionsExample.firstAndLast(List.of()));
    }

    /** Writing through reversed() changes the original list. */
    @Test
    void reversedIsAWriteThroughView() {
        assertEquals(List.of("a", "b", "c", "z"), SequencedCollectionsExample.writeThroughReversedView());
    }

    /** addFirst on a LinkedHashSet moves an existing element to the front. */
    @Test
    void linkedHashSetAddFirstRepositions() {
        assertEquals(List.of("c", "a", "b", "x"), new ArrayList<>(SequencedCollectionsExample.repositionInLinkedHashSet()));
    }

    /** putFirst/putLast/pollFirstEntry on LinkedHashMap. */
    @Test
    void linkedHashMapPutFirstAndPutLast() {
        List<String> log = SequencedCollectionsExample.linkedHashMapOperations();
        assertEquals("map = {a=1, c=3, b=20}", log.get(0));
        assertEquals("pollFirstEntry = a=1, now {c=3, b=20}", log.get(4));
    }

    /** A reversed map is a live view, not a snapshot. */
    @Test
    void reversedMapViewSeesLaterChanges() {
        SequencedMap<String, Integer> map = new LinkedHashMap<>();
        SequencedMap<String, Integer> reversed = map.reversed();
        map.put("x", 1);
        map.put("y", 2);
        assertEquals("y", reversed.firstEntry().getKey()); // a view, not a snapshot
    }

    /** A sorted set cannot honour addFirst: its comparator decides the order. */
    @Test
    void sortedSetRejectsAddFirst() {
        assertEquals("UnsupportedOperationException (order comes from the comparator)",
                SequencedCollectionsExample.addFirstOnSortedSet());
    }

    /** Collections.unmodifiableSequencedCollection allows reads only. */
    @Test
    void unmodifiableWrapperRejectsWrites() {
        assertEquals("unmodifiable, last=y", SequencedCollectionsExample.unmodifiableSequencedView());
    }

    /** List.of is immutable, so removeFirst throws. */
    @Test
    void immutableListRemoveFirstThrows() {
        assertThrows(UnsupportedOperationException.class, () -> List.of(1, 2).removeFirst());
    }
}
