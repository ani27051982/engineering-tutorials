package unit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java22.ffm.ForeignFunctionMemoryExample;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ForeignFunctionMemoryExample} (standard in Java 22, JEP 454): downcalls,
 * upcalls, struct layouts and the lifetime/bounds safety checks.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ForeignFunctionMemoryExampleTest {

    /** strlen counts UTF-8 bytes, not chars: non-ASCII letters take two bytes. */
    @Test
    void strlenCountsUtf8Bytes() {
        assertEquals(0, ForeignFunctionMemoryExample.strlen(""));
        assertEquals(3, ForeignFunctionMemoryExample.strlen("abc"));
        assertEquals(2, ForeignFunctionMemoryExample.strlen("\u00e9")); // one char, two UTF-8 bytes
    }

    /** C qsort calls back into a Java comparator through an upcall stub. */
    @Test
    void qsortWithJavaComparatorUpcall() {
        assertArrayEquals(new int[] {-4, 0, 2, 2, 9}, ForeignFunctionMemoryExample.qsort(new int[] {2, 9, -4, 2, 0}));
        assertArrayEquals(new int[0], ForeignFunctionMemoryExample.qsort(new int[0]));
    }

    /** The input array is copied off-heap, so the caller's array is untouched. */
    @Test
    void qsortDoesNotModifyInput() {
        int[] input = {3, 1, 2};
        ForeignFunctionMemoryExample.qsort(input);
        assertArrayEquals(new int[] {3, 1, 2}, input);
    }

    /** Struct and sequence layouts give the expected sizes and values. */
    @Test
    void structAndSequenceLayouts() {
        assertEquals("(1, 2), 8 bytes", ForeignFunctionMemoryExample.pointRoundTrip(1, 2));
        assertEquals(0 + 11 + 22, ForeignFunctionMemoryExample.sumOfPoints(3));
    }

    /** A heap segment wraps an int[] without copying: 10 ints are 40 bytes. */
    @Test
    void heapSegmentWrapsJavaArray() {
        assertEquals(40, ForeignFunctionMemoryExample.heapSegmentSize(new int[10]));
    }

    /** Safety: a segment of a closed arena can no longer be read. */
    @Test
    void accessAfterCloseIsRejected() {
        MemorySegment segment;
        try (Arena arena = Arena.ofConfined()) {
            segment = arena.allocate(JAVA_INT);
        }
        MemorySegment closed = segment;
        assertThrows(IllegalStateException.class, () -> closed.get(JAVA_INT, 0));
    }

    /** Safety: reading past the end throws instead of reading foreign memory. */
    @Test
    void outOfBoundsAccessIsRejected() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment four = arena.allocate(4);
            assertThrows(IndexOutOfBoundsException.class, () -> four.get(JAVA_INT, 4));
        }
    }

    /** A confined arena's memory may only be touched by the thread that opened it. */
    @Test
    void confinedSegmentRejectsOtherThreads() throws Exception {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = arena.allocate(JAVA_INT);
            Throwable[] seen = new Throwable[1];
            Thread other = Thread.ofPlatform().start(() -> {
                try {
                    segment.get(JAVA_INT, 0);
                } catch (Throwable t) {
                    seen[0] = t;
                }
            });
            other.join();
            assertEquals(WrongThreadException.class, seen[0].getClass());
        }
    }
}
