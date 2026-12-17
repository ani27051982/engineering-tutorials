package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.streams.ParallelStreamsExample;
import com.tutorials.java8.streams.PrimitiveStreamsExample;
import com.tutorials.java8.streams.StreamsExample;
import java.util.Arrays;
import java.util.Collections;
import java.util.IntSummaryStatistics;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the Stream API lessons: {@link StreamsExample},
 * {@link PrimitiveStreamsExample} and {@link ParallelStreamsExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StreamsTest {

    private final List<String> words = Arrays.asList("stream", "map", "filter", "of", "lambda", "fold");

    @Test
    void pipelineEqualsEquivalentLoop() {
        assertEquals(StreamsExample.longWordsUpperSortedLoop(words), StreamsExample.longWordsUpperSorted(words));
        assertEquals(Arrays.asList("FILTER", "FOLD", "LAMBDA", "STREAM"), StreamsExample.longWordsUpperSorted(words));
    }

    @Test
    void reduceWithAndWithoutIdentity() {
        assertEquals(10, StreamsExample.sumWithReduce(Arrays.asList(1, 2, 3, 4)));
        assertEquals(0, StreamsExample.sumWithReduce(Collections.<Integer>emptyList())); // identity
        assertEquals("stream", StreamsExample.longestWord(words)); // first of the 6-letter ties
        assertEquals("(none)", StreamsExample.longestWord(Collections.<String>emptyList()));
    }

    @Test
    void flatMapFlattensAndDistinctRemovesDuplicates() {
        assertEquals(Arrays.asList("be", "not", "or", "to"),
                StreamsExample.distinctWords(Arrays.asList("To be or", "not to BE")));
    }

    @Test
    void pipelineIsLazyAndShortCircuits() {
        List<String> log = StreamsExample.laziness();
        assertEquals("pipeline built, nothing ran yet: true", log.get(0));
        // Elements flow one at a time: a is mapped before bb is even pulled.
        assertTrue(log.indexOf("map a") < log.indexOf("source bb"));
        assertFalse(log.contains("source dddd")); // limit(2) stopped the source
    }

    @Test
    void matchingAndInfiniteSources() {
        assertEquals("anyNegative=false, allSmall=true, noneZero=true, firstEven=8",
                StreamsExample.matching(Arrays.asList(3, 7, 8, 10, 15)));
        assertTrue(StreamsExample.infiniteSources().startsWith("powers=[1, 2, 4, 8, 16]"));
        // allMatch on an empty stream is vacuously true; findFirst is empty.
        assertEquals("anyNegative=false, allSmall=true, noneZero=true, firstEven=none",
                StreamsExample.matching(Collections.<Integer>emptyList()));
    }

    @Test
    void pagingWithSkipAndLimit() {
        List<String> items = Arrays.asList("a", "b", "c", "d", "e");
        assertEquals(Arrays.asList("c", "d"), StreamsExample.page(items, 1, 2));
        assertEquals(Arrays.asList("e"), StreamsExample.page(items, 2, 2));
        assertTrue(StreamsExample.page(items, 5, 2).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> StreamsExample.page(items, 0, 0));
    }

    @Test
    void streamCanOnlyBeConsumedOnce() {
        assertEquals("stream has already been operated upon or closed", StreamsExample.reuseFails());
    }

    @Test
    void primitiveRangesSumsAndAverages() {
        assertEquals("range(1,3)=[1, 2], rangeClosed(1,3)=[1, 2, 3]", PrimitiveStreamsExample.ranges(3));
        assertEquals(11, PrimitiveStreamsExample.totalLength(Arrays.asList("java", "streams")));
        assertEquals(5.0, PrimitiveStreamsExample.average(2, 4, 9).getAsDouble(), 1e-9);
        assertFalse(PrimitiveStreamsExample.average().isPresent());
    }

    @Test
    void summaryStatisticsInOnePass() {
        IntSummaryStatistics st = PrimitiveStreamsExample.stats(4, 8, 15, 16, 23, 42);
        assertEquals(6, st.getCount());
        assertEquals(108, st.getSum());
        assertEquals(4, st.getMin());
        assertEquals(42, st.getMax());
        // Empty statistics use extreme sentinels, not exceptions.
        assertEquals(Integer.MAX_VALUE, PrimitiveStreamsExample.stats().getMin());
    }

    @Test
    void factorialBoundsAndValues() {
        assertEquals(1, PrimitiveStreamsExample.factorial(0));
        assertEquals(2432902008176640000L, PrimitiveStreamsExample.factorial(20));
        assertThrows(IllegalArgumentException.class, () -> PrimitiveStreamsExample.factorial(21));
        assertThrows(IllegalArgumentException.class, () -> PrimitiveStreamsExample.factorial(-1));
    }

    @Test
    void mapToObjAndChars() {
        assertEquals(Arrays.asList("item-1", "item-2"), PrimitiveStreamsExample.labels(2));
        assertEquals(7, PrimitiveStreamsExample.countVowels("Functional Programming"));
        assertEquals(0, PrimitiveStreamsExample.countVowels(""));
    }

    @Test
    void parallelResultsMatchSequentialWhenUsedCorrectly() {
        assertEquals(ParallelStreamsExample.sumOfSquaresSequential(10_000),
                ParallelStreamsExample.sumOfSquaresParallel(10_000));
        assertEquals(Arrays.asList(2, 4, 6, 8, 10), ParallelStreamsExample.evensCollected(10));
        assertEquals(ParallelStreamsExample.evensCollected(1000), ParallelStreamsExample.evensViaSharedList(1000));
        assertEquals("1 2 3 4 5", ParallelStreamsExample.forEachOrdered(5));
    }

    @Test
    void wrongIdentityIsAtLeastAsBadInParallel() {
        assertEquals(20, ParallelStreamsExample.wrongIdentitySequential(4)); // 10 + 1+2+3+4
        // Parallel adds the bogus identity once per chunk: never less than the sequential result.
        assertTrue(ParallelStreamsExample.wrongIdentityParallel(4) >= 20);
    }
}
