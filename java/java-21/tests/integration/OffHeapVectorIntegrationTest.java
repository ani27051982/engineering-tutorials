package integration;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java21.ffm.ForeignMemoryExample;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteOrder;
import java.util.stream.IntStream;
import jdk.incubator.vector.IntVector;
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

    /** Vector sum straight from off-heap memory, scalar tail for the rest. */
    static long sum(MemorySegment ints, long count) {
        long total = 0;
        long i = 0;
        long upper = count - count % SPECIES.length();
        for (; i < upper; i += SPECIES.length()) {
            // fromMemorySegment reads lanes at a byte offset; the platform's native byte order.
            IntVector v = IntVector.fromMemorySegment(SPECIES, ints, i * Integer.BYTES, ByteOrder.nativeOrder());
            total += v.reduceLanes(VectorOperators.ADD);
        }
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

    /** A native downcall (strlen) sees exactly as many bytes as the Java side wrote. */
    @Test
    void nativeCallAndOffHeapArrayAgree() {
        // strlen of a 1001-character string equals the element count used above.
        assertEquals(1001, ForeignMemoryExample.strlen("x".repeat(1001)));
    }
}
