package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java21.recordpatterns.RecordPatternsExample;
import com.tutorials.java21.switchpatterns.SwitchPatternsExample;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedCollection;
import java.util.SequencedMap;
import java.util.SequencedSet;
import java.util.SortedSet;
import java.util.TreeSet;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: named tests that pin Java 21 behaviour which is easy to break or easy
 * to misremember. Each name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** Sequenced collections were retrofitted: existing types now implement the new interfaces. */
    @Test
    void existingCollectionTypesAreSequenced() {
        assertTrue(SequencedCollection.class.isAssignableFrom(List.class));
        assertTrue(SequencedCollection.class.isAssignableFrom(java.util.Deque.class));
        assertTrue(SequencedSet.class.isAssignableFrom(LinkedHashSet.class));
        assertTrue(SequencedSet.class.isAssignableFrom(SortedSet.class));
        assertTrue(SequencedMap.class.isAssignableFrom(LinkedHashMap.class));
        // HashSet has no defined order, so it must NOT be sequenced.
        assertFalse(SequencedCollection.class.isAssignableFrom(java.util.HashSet.class));
    }

    /** reversed() of a list is a view: later changes to the original show through. */
    @Test
    void listReversedIsAViewNotACopy() {
        List<Integer> list = new ArrayList<>(List.of(1, 2));
        List<Integer> reversed = list.reversed();
        list.add(3);
        assertEquals(List.of(3, 2, 1), reversed);
    }

    /** getFirst() on an empty list throws NoSuchElementException, not IndexOutOfBounds. */
    @Test
    void getFirstOnEmptyListThrowsNoSuchElement() {
        assertThrows(java.util.NoSuchElementException.class, () -> new ArrayList<>().getFirst());
    }

    /** putLast of an existing key moves it to the end (it does not keep the old position). */
    @Test
    void linkedHashMapPutLastMovesExistingKey() {
        LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
        map.put("a", 1);
        map.put("b", 2);
        map.putLast("a", 3);
        assertEquals("{b=2, a=3}", map.toString());
    }

    /** TreeSet is sequenced but its order is fixed by the comparator. */
    @Test
    void sortedSetAddFirstIsUnsupported() {
        Collection<Integer> set = new TreeSet<>(List.of(1));
        assertThrows(UnsupportedOperationException.class, () -> ((TreeSet<Integer>) set).addLast(0));
    }

    /** A pattern switch without case null still throws NPE: case null is opt-in. */
    @Test
    void patternSwitchWithoutCaseNullThrowsNpe() {
        assertThrows(NullPointerException.class, () -> SwitchPatternsExample.areaWithoutNullCase(null));
    }

    /** Record patterns never match null, even at the top level. */
    @Test
    void recordPatternDoesNotMatchNull() {
        Object nothing = null;
        assertFalse(nothing instanceof RecordPatternsExample.Point(var x, var y));
    }

    /** The new bounded indexOf throws on a bad range; the old two-arg form clamps silently. */
    @Test
    void boundedIndexOfThrowsWhereOldIndexOfClamps() {
        assertEquals(-1, "abc".indexOf('a', 99));
        assertThrows(StringIndexOutOfBoundsException.class, () -> "abc".indexOf('a', 0, 99));
    }

    /** Math.clamp validates its range instead of silently returning nonsense. */
    @Test
    void mathClampRejectsMinGreaterThanMax() {
        assertThrows(IllegalArgumentException.class, () -> Math.clamp(5, 10, 0));
    }

    /** Virtual threads are always daemon threads, so they never keep the JVM alive. */
    @Test
    void virtualThreadsAreAlwaysDaemon() {
        assertTrue(Thread.ofVirtual().unstarted(() -> { }).isDaemon());
    }

    /** Code running on a virtual thread sees isVirtual() == true; the test thread itself is a platform thread. */
    @Test
    void threadOfVirtualReportsVirtual() throws Exception {
        boolean[] virtual = new boolean[1];
        Thread.startVirtualThread(() -> virtual[0] = Thread.currentThread().isVirtual()).join();
        assertTrue(virtual[0]);
        assertFalse(Thread.currentThread().isVirtual()); // JUnit runs tests on a platform thread
    }

    /** Thread.getId() is deprecated since 19; threadId() is the replacement and is unique. */
    @Test
    void threadIdIsPositiveAndUnique() {
        Thread a = Thread.ofVirtual().unstarted(() -> { });
        Thread b = Thread.ofVirtual().unstarted(() -> { });
        assertTrue(a.threadId() > 0);
        assertFalse(a.threadId() == b.threadId());
    }

    /** Digits have the Unicode Emoji property: a common surprise when filtering "emoji". */
    @Test
    void digitsAreEmojiButNotEmojiPresentation() {
        assertTrue(Character.isEmoji('0'));
        assertFalse(Character.isEmojiPresentation('0'));
    }

    /** splitWithDelimiters keeps a leading empty string when the input starts with a delimiter. */
    @Test
    void splitWithDelimitersKeepsLeadingEmptyString() {
        assertEquals(List.of("", ",", "a"), List.of(",a".splitWithDelimiters(",", 0)));
    }

    /** The preview string template STR is implicitly imported in Java 21 preview code. */
    @Test
    void strTemplateProcessorIsImplicitlyAvailable() {
        int x = 1;
        assertEquals("x=1", STR."x=\{x}");
    }
}
