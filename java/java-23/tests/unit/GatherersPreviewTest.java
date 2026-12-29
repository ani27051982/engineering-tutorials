package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java23.preview.gatherers.GatherersExample;
import java.util.List;
import java.util.stream.Gatherers;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link GatherersExample} (JEP 473, second PREVIEW in Java 23): built-in gatherers,
 * custom stateful and short-circuiting gatherers, a finisher, and composition.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GatherersPreviewTest {

    /** windowFixed keeps a short last window; an empty stream gives no windows. */
    @Test
    void fixedWindows() {
        assertEquals(List.of(List.of(1, 2), List.of(3)), GatherersExample.fixedWindows(List.of(1, 2, 3), 2));
        assertEquals(List.of(), GatherersExample.fixedWindows(List.of(), 2));
    }

    /** Error path: a window size below 1 is rejected when the gatherer is created. */
    @Test
    void windowSizeMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> GatherersExample.fixedWindows(List.of(1), 0));
    }

    /** scan emits one running total per element. */
    @Test
    void runningTotals() {
        assertEquals(List.of(5, 5, 8), GatherersExample.runningTotals(List.of(5, 0, 3)));
    }

    /** windowSliding with fewer elements than the window emits one short window. */
    @Test
    void movingAverage() {
        assertEquals(List.of(1.5, 2.5), GatherersExample.movingAverage(List.of(1, 2, 3), 2));
        assertEquals(List.of(2.0), GatherersExample.movingAverage(List.of(1, 3), 5));
    }

    /** distinctBy keeps the first element per key, in encounter order. */
    @Test
    void distinctByKeepsFirst() {
        assertEquals(List.of("one", "three"),
                Stream.of("one", "two", "three", "six").gather(GatherersExample.distinctBy(String::length)).toList());
    }

    /** takeUntilIncluding stops an infinite stream and includes the matching element. */
    @Test
    void takeUntilIncludingShortCircuits() {
        assertEquals(List.of(10, 20, 30),
                Stream.iterate(10, i -> i + 10).gather(GatherersExample.takeUntilIncluding(i -> i >= 30)).toList());
    }

    /** The finisher flushes the last batch; an oversized item gets a batch of its own. */
    @Test
    void batchByLength() {
        assertEquals(List.of(List.of("ab", "cd"), List.of("efghij"), List.of("k")),
                Stream.of("ab", "cd", "efghij", "k").gather(GatherersExample.batchByLength(5)).toList());
        assertEquals(List.of(), Stream.<String>empty().gather(GatherersExample.batchByLength(5)).toList());
        // Downstream stops after one batch: the gatherer stops too, also on an endless stream.
        assertEquals(List.of(List.of("ab", "ab")),
                Stream.generate(() -> "ab").gather(GatherersExample.batchByLength(5)).limit(1).toList());
    }

    /** Error path: a non-positive batch size is a programming error. */
    @Test
    void batchSizeMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> GatherersExample.batchByLength(0));
    }

    /** andThen chains two gatherers into one. */
    @Test
    void composition() {
        assertEquals(List.of(List.of("apple", "banana")), GatherersExample.composed(List.of("apple", "apricot", "banana")));
    }

    /** mapConcurrent runs in parallel virtual threads but keeps the encounter order. */
    @Test
    void mapConcurrentKeepsOrder() {
        assertEquals(List.of(9, 1, 4), Stream.of(3, 1, 2).gather(Gatherers.mapConcurrent(3, i -> i * i)).toList());
    }
}
