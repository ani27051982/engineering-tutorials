package integration;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java22.ffm.ForeignFunctionMemoryExample;
import com.tutorials.java22.listformat.ListFormatExample;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test combining Java 22 features into a small "score report": scores are sorted by
 * C's {@code qsort} through an FFM upcall, summed by the Vector API straight from native memory,
 * unnamed variables skip what the report does not need, and {@code ListFormat} writes the sentence.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class NativeReportIntegrationTest {

    private static final VectorSpecies<Integer> SPECIES = IntVector.SPECIES_PREFERRED;

    /** A player's result; the report ignores the timestamp. */
    record Result(String player, int score, long timestamp) {
    }

    /** Vector sum over an off-heap int array. */
    static long vectorSum(MemorySegment ints, int count) {
        long sum = 0;
        int i = 0;
        for (; i < SPECIES.loopBound(count); i += SPECIES.length()) {
            sum += IntVector.fromMemorySegment(SPECIES, ints, (long) i * Integer.BYTES, ByteOrder.nativeOrder())
                    .reduceLanes(VectorOperators.ADD);
        }
        for (; i < count; i++) {
            sum += ints.getAtIndex(JAVA_INT, i);
        }
        return sum;
    }

    /** FFM downcall + upcall (C qsort with a Java comparator), Vector API sum, ListFormat and unnamed variables build one report. */
    @Test
    void buildsReportFromNativeSortAndVectorSum() {
        List<Result> results = List.of(new Result("ann", 30, 1L), new Result("bob", 10, 2L),
                new Result("cy", 20, 3L), new Result("dee", 40, 4L));
        int[] scores = results.stream()
                .mapToInt(r -> r instanceof Result(var _, int score, var _) ? score : 0) // unnamed patterns
                .toArray();

        int[] sorted = ForeignFunctionMemoryExample.qsort(scores);
        long total;
        try (Arena arena = Arena.ofConfined()) {
            total = vectorSum(arena.allocateFrom(JAVA_INT, sorted), sorted.length);
        }
        String sentence = "Scores " + ListFormatExample.andList(Arrays.stream(sorted).mapToObj(String::valueOf).toList())
                + " add up to " + total;
        assertEquals("Scores 10, 20, 30, and 40 add up to 100", sentence);
    }

    /** Every length 0..39 exercises the vector loop and its scalar tail. */
    @Test
    void vectorSumHandlesTailsOfAnyLength() {
        for (int n = 0; n < 40; n++) {
            int[] values = new int[n];
            Arrays.fill(values, 3);
            try (Arena arena = Arena.ofConfined()) {
                assertEquals(3L * n, vectorSum(arena.allocateFrom(JAVA_INT, values), n));
            }
        }
    }
}
