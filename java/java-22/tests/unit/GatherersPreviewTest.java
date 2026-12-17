package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java22.preview.gatherers.GatherersExample;
import java.util.List;
import java.util.stream.Gatherers;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link GatherersExample} (PREVIEW in Java 22, JEP 461): built-in and custom
 * gatherers, short-circuiting and composition.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GatherersPreviewTest {

    /** windowFixed keeps a short last window; empty input gives no windows. */
    @Test
    void fixedWindowsKeepShortLastWindow() {
        assertEquals(List.of(List.of(1, 2), List.of(3)), GatherersExample.fixedWindows(List.of(1, 2, 3), 2));
        assertEquals(List.of(), GatherersExample.fixedWindows(List.of(), 2));
    }

    /** A sliding window larger than the input emits the whole input once. */
    @Test
    void slidingWindowLargerThanInputGivesOneWindow() {
        assertEquals(List.of(List.of(1, 2)), GatherersExample.slidingWindows(List.of(1, 2), 5));
    }

    /** Error path: window size 0 is rejected when the gatherer is created. */
    @Test
    void windowSizeMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> Gatherers.windowFixed(0));
    }

    /** scan emits running totals; fold emits one result, the initial value for empty input. */
    @Test
    void scanAndFold() {
        assertEquals(List.of(5, 5, 6), GatherersExample.runningTotals(List.of(5, 0, 1)));
        assertEquals("", GatherersExample.foldToText(List.of())); // fold emits its initial value for empty input
    }

    /** The custom distinctBy gatherer keeps the first element for each key. */
    @Test
    void distinctByKeepsFirstPerKey() {
        assertEquals(List.of("ant", "bee"),
                Stream.of("ant", "ape", "bee", "bat").gather(GatherersExample.distinctBy(s -> s.charAt(0))).toList());
    }

    /** A short-circuiting gatherer ends an infinite stream. */
    @Test
    void takeUntilIncludingShortCircuitsInfiniteStream() {
        assertEquals(List.of(1, 2, 3), Stream.iterate(1, i -> i + 1)
                .gather(GatherersExample.takeUntilIncluding(i -> i == 3)).toList());
    }

    /** andThen joins two gatherers into one. */
    @Test
    void composedGatherers() {
        assertEquals(List.of(List.of("a1", "b1"), List.of("c1")),
                GatherersExample.composed(List.of("a1", "a2", "b1", "c1", "c2")));
    }
}
