package unit.preview;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java20.preview.foreign.ForeignMemory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ForeignMemory} (JEP 434, second preview in Java 20): downcalls, an
 * upcall through qsort, struct layouts, arenas and the safety checks.
 * Needs JDK 20 with the enable-preview flag, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ForeignMemoryTest {

    @Test
    void strlenThroughADowncall() throws Throwable {
        assertEquals(13, ForeignMemory.strlen("Hello, Panama"));
        assertEquals(0, ForeignMemory.strlen(""));
        // UTF-8: "é" is two bytes in the C string.
        assertEquals(2, ForeignMemory.strlen("\u00e9"));
    }

    @Test
    void qsortCallsBackIntoJava() throws Throwable {
        assertArrayEquals(new int[] {1, 3, 5, 7, 9}, ForeignMemory.qsort(new int[] {5, 3, 9, 1, 7}));
        assertArrayEquals(new int[] {-2, -2, 0}, ForeignMemory.qsort(new int[] {0, -2, -2}));
        assertArrayEquals(new int[] {42}, ForeignMemory.qsort(new int[] {42}));
    }

    @Test
    void structFieldsThroughVarHandles() {
        assertEquals("3,4 (struct size 8 bytes)", ForeignMemory.pointStruct(3, 4));
        assertEquals("-1,2147483647 (struct size 8 bytes)", ForeignMemory.pointStruct(-1, Integer.MAX_VALUE));
    }

    @Test
    void utf8StringsRoundTrip() {
        assertEquals("caf\u00e9 (6 bytes incl. NUL)", ForeignMemory.utf8RoundTrip("caf\u00e9"));
        assertEquals(" (1 bytes incl. NUL)", ForeignMemory.utf8RoundTrip(""));
    }

    @Test
    void safetyChecksTurnBugsIntoExceptions() throws Exception {
        assertEquals("IllegalStateException (scope alive = false)", ForeignMemory.useAfterClose());
        assertEquals("IndexOutOfBoundsException", ForeignMemory.outOfBounds());
        assertEquals("WrongThreadException", ForeignMemory.accessFromOtherThread());
    }

    @Test
    void automaticAndGlobalScopes() {
        assertEquals("auto=7 alive=true, global=9 alive=true", ForeignMemory.otherScopes());
    }
}
