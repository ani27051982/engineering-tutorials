package unit.preview;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java19.preview.foreign.ForeignMemory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ForeignMemory} (JEP 424, preview in Java 19).
 * Needs JDK 19 with the enable-preview flag (and a C library with strlen), so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ForeignMemoryTest {

    @Test
    void strlenIsCalledThroughADowncallHandle() throws Throwable {
        assertEquals(13, ForeignMemory.strlen("Hello, Panama"));
        // Edge case: the empty string is just the NUL terminator.
        assertEquals(0, ForeignMemory.strlen(""));
    }

    @Test
    void strlenCountsUtf8BytesNotChars() throws Throwable {
        // "é" is one char but two UTF-8 bytes in the C string.
        assertEquals(2, ForeignMemory.strlen("\u00e9"));
    }

    @Test
    void nativeArrayRoundTrips() {
        assertArrayEquals(new int[] {0, 1, 4, 9, 16, 25}, ForeignMemory.squaresOffHeap(6));
    }

    @Test
    void structFieldsAreWrittenAndReadThroughVarHandles() {
        assertEquals("3,4 (struct size 8 bytes)", ForeignMemory.pointStruct(3, 4));
        assertEquals(8, ForeignMemory.POINT.byteSize());
    }

    @Test
    void safetyChecksTurnBugsIntoExceptions() throws Exception {
        assertEquals("IndexOutOfBoundsException", ForeignMemory.outOfBounds());
        assertEquals("IllegalStateException", ForeignMemory.useAfterClose());
        assertEquals("WrongThreadException", ForeignMemory.accessFromOtherThread());
    }

    @Test
    void heapSegmentsWriteThroughToTheArray() {
        assertEquals("[1, 20, 3] native=false", ForeignMemory.heapSegment());
    }
}
