package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.gatherers.GatherersExample;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Gatherers;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link GatherersExample} (JEP 485, standard in Java 24): the built-in gatherers
 * of {@link Gatherers} and the four hand-written ones, with normal, edge and error cases.
 *
 * <p>A gatherer is to intermediate operations what a collector is to terminal ones: a pluggable
 * {@code Stream.gather(...)} step with optional state, early stop and a finisher. These tests pin
 * each of those abilities.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GatherersTest {

    @Test
    void fixedWindowsKeepAShortLastWindow() {
        assertEquals(List.of(List.of(1, 2, 3), List.of(4, 5, 6), List.of(7)),
                GatherersExample.fixedWindows(List.of(1, 2, 3, 4, 5, 6, 7), 3));
    }

    @Test
    void fixedWindowsOfAnEmptyStreamAreEmpty() {
        assertEquals(List.of(), GatherersExample.fixedWindows(List.of(), 3));
    }

    @Test
    void windowSizeMustBePositive() {
        // The built-in gatherer validates its argument eagerly, when the gatherer is created.
        assertThrows(IllegalArgumentException.class, () -> GatherersExample.fixedWindows(List.of(1), 0));
    }

    @Test
    void slidingWindowsOverlapByOneLessThanTheirSize() {
        assertEquals(List.of(List.of(1, 2, 3), List.of(2, 3, 4), List.of(3, 4, 5)),
                GatherersExample.slidingWindows(List.of(1, 2, 3, 4, 5), 3));
    }

    @Test
    void slidingWindowLargerThanTheInputGivesOneShortWindow() {
        assertEquals(List.of(List.of(1, 2)), GatherersExample.slidingWindows(List.of(1, 2), 3));
    }

    @Test
    void scanEmitsEveryRunningTotal() {
        assertEquals(List.of(1, 3, 6, 10), GatherersExample.runningTotals(List.of(1, 2, 3, 4)));
    }

    @Test
    void foldEmitsOneValueAtTheEnd() {
        assertEquals("1-2-3", GatherersExample.foldToString(List.of(1, 2, 3)));
    }

    @Test
    void mapConcurrentKeepsInputOrderAndRespectsTheLimit() {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxSeen = new AtomicInteger();
        List<String> result = GatherersExample.mapConcurrently(List.of(5, 4, 3, 2, 1), 2, n -> {
            // Track how many calls overlap; the limit of 2 must never be exceeded.
            maxSeen.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                Thread.sleep(n * 10L); // later elements finish first
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            running.decrementAndGet();
            return "#" + n;
        });
        assertEquals(List.of("#5", "#4", "#3", "#2", "#1"), result);
        assertTrue(maxSeen.get() <= 2, "at most 2 concurrent calls, saw " + maxSeen.get());
    }

    @Test
    void distinctByKeepsTheFirstElementPerKey() {
        assertEquals(List.of("a", "bb", "eee"),
                Stream.of("a", "bb", "c", "dd", "eee").gather(GatherersExample.distinctBy(String::length)).toList());
    }

    @Test
    void takeUntilInclusiveEmitsTheStopElementAndShortCircuits() {
        // An infinite stream proves that the gatherer really stops the pipeline.
        assertEquals(List.of(1, 2, 3),
                Stream.iterate(1, i -> i + 1).gather(GatherersExample.takeUntilInclusive(i -> i < 3)).toList());
    }

    @Test
    void repeatEachCanEmitSeveralElementsPerInputAndRunsInParallel() {
        assertEquals(List.of("a", "a", "b", "b"),
                Stream.of("a", "b").gather(GatherersExample.repeatEach(2)).toList());
        // Gatherer.of (no state) is parallel-capable; encounter order is still preserved.
        assertEquals(3000, IntStream.range(0, 1000).boxed().parallel().gather(GatherersExample.<Integer>repeatEach(3)).count());
    }

    @Test
    void repeatEachZeroTimesDropsEverythingAndNegativeIsRejected() {
        assertEquals(List.of(), Stream.of("a").gather(GatherersExample.repeatEach(0)).toList());
        assertThrows(IllegalArgumentException.class, () -> GatherersExample.repeatEach(-1));
    }

    @Test
    void runsUsesTheFinisherToFlushTheLastGroup() {
        assertEquals(List.of(List.of(1, 1), List.of(2), List.of(3, 3, 3)),
                Stream.of(1, 1, 2, 3, 3, 3).gather(GatherersExample.runs()).toList());
        assertEquals(List.of(), Stream.<Integer>empty().gather(GatherersExample.runs()).toList());
    }

    @Test
    void gatherersCompose() {
        // andThen chains two gatherers into one: windows of 2, then their sizes.
        var composed = Gatherers.<Integer>windowFixed(2).andThen(Gatherers.scan(() -> 0, (sum, w) -> sum + w.size()));
        assertEquals(List.of(2, 4, 5), Stream.of(1, 2, 3, 4, 5).gather(composed).toList());
    }

    @Test
    void demoPrintsAllSections() {
        String output = support.Golden.capture(GatherersExample::demo);
        assertTrue(output.contains("windowFixed(3)"));
        assertTrue(output.contains("runs [[1, 1], [2], [3, 3, 3]]"));
    }

    /** A gatherer stops pushing as soon as the downstream wants no more elements. */
    @Test
    void gatherersStopWhenDownstreamIsFull() {
        assertEquals(List.of(1, 1, 1), Stream.of(1, 2).gather(GatherersExample.repeatEach(3)).limit(3).toList());
        assertEquals(List.of(List.of(1, 1)),
                Stream.of(1, 1, 2, 2, 3).gather(GatherersExample.runs()).limit(1).toList());
    }
}
