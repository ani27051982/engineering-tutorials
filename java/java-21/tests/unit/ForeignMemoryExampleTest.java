package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java21.ffm.ForeignMemoryExample;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ForeignMemoryExample} (third PREVIEW in Java 21, JEP 442).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ForeignMemoryExampleTest {

    /** The native strlen downcall counts the bytes of the C string, empty included. */
    @Test
    void strlenCountsBytes() {
        assertEquals(5, ForeignMemoryExample.strlen("hello"));
        assertEquals(0, ForeignMemoryExample.strlen(""));
    }

    /** C counts UTF-8 bytes, not Java chars: "é" is one char but two bytes. */
    @Test
    void strlenCountsUtf8BytesNotChars() {
        String text = "caf\u00e9";
        assertEquals(text.getBytes(StandardCharsets.UTF_8).length, ForeignMemoryExample.strlen(text));
        assertEquals(5, ForeignMemoryExample.strlen(text));
    }

    /** Off-heap arrays sum correctly, including the empty and negative cases. */
    @Test
    void offHeapSum() {
        assertEquals(0, ForeignMemoryExample.sumOffHeap());
        assertEquals(-3, ForeignMemoryExample.sumOffHeap(-1, -2));
    }

    /** A struct layout of two ints is 8 bytes and round-trips its fields. */
    @Test
    void structLayoutIsTwoInts() {
        assertEquals(8, ForeignMemoryExample.POINT.byteSize());
        assertEquals("point(-1, 7) in 8 bytes", ForeignMemoryExample.structRoundTrip(-1, 7));
    }

    /** Safety: memory of a closed arena and out-of-bounds offsets throw instead of crashing. */
    @Test
    void closedArenaAndBoundsAreChecked() {
        assertEquals("IllegalStateException (memory already freed)", ForeignMemoryExample.useAfterClose());
        assertEquals("IndexOutOfBoundsException", ForeignMemoryExample.outOfBounds());
    }
}
