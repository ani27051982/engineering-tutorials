package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java23.unsafedeprecation.UnsafeDeprecationExample;
import com.tutorials.java23.vectorapi.VectorApiExample;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: a library "migrates off {@code sun.misc.Unsafe}" (JEP 471). A metrics
 * buffer used to live in {@code Unsafe.allocateMemory}; now it lives in an FFM {@link Arena},
 * is counted with a {@code VarHandle} instead of {@code compareAndSwapInt}, and is summed with
 * the Vector API. All three replacements must agree with each other and with plain Java.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class MemoryMigrationIntegrationTest {

    /** Off-heap buffer -> int[] -> Vector sum, compared with the FFM sum and a scalar stream sum. */
    @Test
    void offHeapBufferSummedThreeWays() {
        int count = 1_000;
        try (Arena arena = Arena.ofConfined()) {
            // Fill an off-heap buffer, as the old code did with putInt(address + 4 * i, value).
            MemorySegment buffer = arena.allocate(ValueLayout.JAVA_INT, count);
            for (int i = 0; i < count; i++) {
                buffer.setAtIndex(ValueLayout.JAVA_INT, i, i + 1);
            }
            // Copy out to the heap in one call, then let the Vector API sum it.
            int[] onHeap = buffer.toArray(ValueLayout.JAVA_INT);
            int vectorSum = VectorApiExample.sum(onHeap);
            long ffmSum = UnsafeDeprecationExample.offHeapSum(LongStream.rangeClosed(1, count).toArray());
            assertEquals(500_500, vectorSum);
            assertEquals(500_500L, ffmSum);
            assertEquals(IntStream.rangeClosed(1, count).sum(), vectorSum);
        }
    }

    /** Reading past the end of a segment is an exception, not a silent read of foreign memory. */
    @Test
    void outOfBoundsAccessIsCaught() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buffer = arena.allocate(ValueLayout.JAVA_INT, 4);
            org.junit.jupiter.api.Assertions.assertThrows(IndexOutOfBoundsException.class,
                    () -> buffer.getAtIndex(ValueLayout.JAVA_INT, 4));
        }
    }

    /** Many virtual threads count events through the VarHandle without losing updates. */
    @Test
    void concurrentCountersStayExact() throws Exception {
        assertEquals(16 * 2_000, UnsafeDeprecationExample.atomicIncrements(16, 2_000));
    }
}
