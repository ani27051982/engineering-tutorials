package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java12.constants.ConstantsApiExample;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ConstantsApiExample}: descriptors, resolution and Constable.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ConstantsApiExampleTest {

    /** ClassDesc descriptors for classes, arrays and primitives. */
    @Test
    void classDescriptors() {
        ClassDesc string = ConstantsApiExample.describeClass("java.lang.String");
        assertEquals("Ljava/lang/String;", string.descriptorString());
        assertEquals("String", string.displayName());
        assertEquals("[[Ljava/lang/String;", string.arrayType(2).descriptorString());
        assertEquals("I", ConstantDescs.CD_int.descriptorString());
    }

    /** A class that does not exist can still be described, but not resolved. */
    @Test
    void describeWithoutLoading() {
        ClassDesc ghost = ConstantsApiExample.describeClass("com.example.Ghost");
        assertEquals("Lcom/example/Ghost;", ghost.descriptorString());
        assertThrows(ClassNotFoundException.class, () -> ConstantsApiExample.resolve(ghost));
    }

    /** Invalid binary names are rejected. */
    @Test
    void invalidNameRejected() {
        assertThrows(IllegalArgumentException.class, () -> ConstantsApiExample.describeClass("not;valid"));
    }

    /** Method type and handle descriptors. */
    @Test
    void methodDescriptors() {
        assertEquals("(Ljava/lang/String;)I", ConstantsApiExample.stringToInt().descriptorString());
        DirectMethodHandleDesc length = ConstantsApiExample.stringLength();
        assertEquals("length", length.methodName());
        assertEquals(DirectMethodHandleDesc.Kind.VIRTUAL, length.kind());
    }

    /** Resolving the handle and invoking it. */
    @Test
    void invokeResolvedHandle() throws Throwable {
        assertEquals(5, ConstantsApiExample.invokeLength("hello"));
        assertEquals(0, ConstantsApiExample.invokeLength(""));
        assertSame(List.class, ConstantsApiExample.resolve(ClassDesc.of("java.util.List")));
    }

    /** Constable types describe themselves. */
    @Test
    void constables() {
        assertEquals(Optional.of("x"), ConstantsApiExample.describe("x"));
        assertEquals(Optional.of(7), ConstantsApiExample.describe(7));
        assertEquals(Optional.of(ConstantDescs.CD_String), ConstantsApiExample.describe(String.class));
    }

    /** Class.arrayType / componentType / descriptorString (also new in 12). */
    @Test
    void classTypeDescriptorMethods() {
        assertEquals(String[].class, String.class.arrayType());
        assertEquals(int.class, int[].class.componentType());
        assertEquals("[I", int[].class.descriptorString());
        assertTrue(ClassDesc.of("java.lang.Object").arrayType().isArray());
        assertFalse(ConstantDescs.CD_Object.isPrimitive());
    }
}
