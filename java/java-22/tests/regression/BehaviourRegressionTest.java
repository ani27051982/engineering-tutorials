package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: named tests pinning Java 22 behaviour that changed in this release
 * or is easy to get wrong. Each name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** JEP 456: '_' is a real unnamed variable now; it may be declared twice in one scope. */
    @Test
    void underscoreMayBeDeclaredRepeatedly() {
        int count = 0;
        for (var _ : List.of(1, 2)) {
            var _ = "ignored";
            var _ = "ignored too";
            count++;
        }
        assertEquals(2, count);
    }

    /** JEP 454: layout var handles take an extra base-offset coordinate since the API went final. */
    @Test
    void layoutVarHandleHasBaseOffsetCoordinate() {
        VarHandle handle = MemoryLayout.structLayout(ValueLayout.JAVA_INT.withName("v"))
                .varHandle(MemoryLayout.PathElement.groupElement("v"));
        assertEquals(List.of(MemorySegment.class, long.class), handle.coordinateTypes());
    }

    /** JEP 454: final name is allocateFrom; it NUL-terminates strings. */
    @Test
    void allocateFromAddsNulTerminator() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment text = arena.allocateFrom("abc");
            assertEquals(4, text.byteSize());
            assertEquals("abc", text.getString(0));
        }
    }

    /** JEP 454: the native linker can find standard C functions in its default lookup. */
    @Test
    void defaultLookupFindsStrlen() {
        assertTrue(Linker.nativeLinker().defaultLookup().find("strlen").isPresent());
        assertFalse(Linker.nativeLinker().defaultLookup().find("no_such_function_xyz").isPresent());
    }

    /** Java 22 behaviour change: CLDR era names, so the ROOT locale prints CE/BCE, not AD/BC. */
    @Test
    void rootLocaleEraIsCeSinceJava22() {
        assertEquals("CE", DateTimeFormatter.ofPattern("G", Locale.ROOT).format(LocalDate.of(2024, 3, 19)));
    }

    /** Class.forPrimitiveName returns null rather than throwing for non-primitive names. */
    @Test
    void forPrimitiveNameReturnsNullNotException() {
        assertNull(Class.forPrimitiveName("String"));
        assertEquals(int.class, Class.forPrimitiveName("int"));
    }

    /** Thread.countStackFrames() was removed in Java 22 (it had thrown UnsupportedOperationException since 14). */
    @Test
    void threadCountStackFramesIsRemoved() {
        assertThrows(NoSuchMethodException.class, () -> Thread.class.getMethod("countStackFrames"));
    }

    /** The UTF-32 constants are the same charsets that forName returns. */
    @Test
    void utf32ConstantsMatchForName() {
        assertEquals(java.nio.charset.Charset.forName("UTF-32"), java.nio.charset.StandardCharsets.UTF_32);
        assertEquals(java.nio.charset.Charset.forName("UTF-32LE"), java.nio.charset.StandardCharsets.UTF_32LE);
    }
}
