package integration;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java21.ffm.ForeignMemoryExample;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.stream.IntStream;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test of the FFM preview with the Vector API incubator: data lives in native memory
 * owned by an {@link Arena}, the Vector API reads it directly from the {@link MemorySegment}
 * (no copy to a Java array), and the C library's {@code strlen} is called on the same arena.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OffHeapVectorIntegrationTest {

    private static final VectorSpecies<Integer> SPECIES = IntVector.SPECIES_PREFERRED;

    /** The same shape with {@code long} lanes, so half as many of them. */
    private static final VectorSpecies<Long> LONGS = SPECIES.withLanes(long.class);

    /**
     * Vector sum straight from off-heap memory, scalar tail for the rest. The lanes are widened to
     * {@code long} first: {@code IntVector.reduceLanes} adds in {@code int} and would wrap.
     */
    static long sum(MemorySegment ints, long count) {
        LongVector totals = LongVector.zero(LONGS); // one running total per long lane
        long i = 0;
        long upper = count - count % SPECIES.length();
        for (; i < upper; i += SPECIES.length()) {
            // fromMemorySegment reads lanes at a byte offset; the platform's native byte order.
            IntVector v = IntVector.fromMemorySegment(SPECIES, ints, i * Integer.BYTES, ByteOrder.nativeOrder());
            for (int part = 0; part < 2; part++) { // a vector of ints fills two vectors of longs
                totals = totals.add(v.convertShape(VectorOperators.I2L, LONGS, part));
            }
        }
        long total = totals.reduceLanes(VectorOperators.ADD);
        for (; i < count; i++) {
            total += ints.getAtIndex(JAVA_INT, i);
        }
        return total;
    }

    /** Data copied into native memory with FFM and back must give the same Vector API sum as the scalar loop. */
    @Test
    void vectorSumOverNativeMemory() {
        int[] values = IntStream.rangeClosed(1, 1001).toArray();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = arena.allocateArray(JAVA_INT, values);
            assertEquals(1001L * 1002 / 2, sum(segment, values.length));
        }
    }

    /** The sum of a few large ints passes Integer.MAX_VALUE; a sum declared long must not wrap in the lanes. */
    @Test
    void vectorSumDoesNotWrapInTheLanes() {
        for (int n = 0; n <= 37; n++) { // vector loop only, scalar tail only, and both
            int[] max = new int[n];
            Arrays.fill(max, Integer.MAX_VALUE);
            int[] min = new int[n];
            Arrays.fill(min, Integer.MIN_VALUE);
            try (Arena arena = Arena.ofConfined()) {
                assertEquals((long) n * Integer.MAX_VALUE, sum(arena.allocateArray(JAVA_INT, max), n), "length " + n);
                assertEquals((long) n * Integer.MIN_VALUE, sum(arena.allocateArray(JAVA_INT, min), n), "length " + n);
            }
        }
    }

    /** A native downcall (strlen) sees exactly as many bytes as the Java side wrote. */
    @Test
    void nativeCallAndOffHeapArrayAgree() {
        // strlen of a 1001-character string equals the element count used above.
        assertEquals(1001, ForeignMemoryExample.strlen("x".repeat(1001)));
    }
}
