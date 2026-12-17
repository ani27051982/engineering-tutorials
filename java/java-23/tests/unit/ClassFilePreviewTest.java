package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java23.preview.classfile.ClassFileExample;
import java.lang.classfile.ClassFile;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ClassFileExample} (JEP 466, second PREVIEW in Java 23): generate, parse,
 * verify, transform and load a class without any third-party bytecode library.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ClassFilePreviewTest {

    /** The generated class starts with the class-file magic number 0xCAFEBABE. */
    @Test
    void generatedBytesAreAClassFile() {
        byte[] bytes = ClassFileExample.generateCalculator();
        assertEquals(0xCAFEBABE, ((bytes[0] & 0xFF) << 24) | ((bytes[1] & 0xFF) << 16) | ((bytes[2] & 0xFF) << 8) | (bytes[3] & 0xFF));
    }

    /** Parsing gives back the three methods with their descriptors, in declaration order. */
    @Test
    void parsedMethods() {
        assertEquals(List.of("answer ()I", "add (II)I", "twice (I)I"),
                ClassFileExample.methods(ClassFileExample.generateCalculator()));
    }

    /** The generated code passes the verifier: stack maps were computed for us. */
    @Test
    void generatedCodeVerifies() {
        assertEquals(0, ClassFileExample.verificationErrors(ClassFileExample.generateCalculator()));
    }

    /** A transform that drops one method keeps the others untouched. */
    @Test
    void transformDropsOnlyTheNamedMethod() {
        byte[] original = ClassFileExample.generateCalculator();
        assertEquals(List.of("answer ()I", "add (II)I"),
                ClassFileExample.methods(ClassFileExample.withoutMethod(original, "twice")));
        // Dropping a name that does not exist copies the class unchanged.
        assertEquals(ClassFileExample.methods(original),
                ClassFileExample.methods(ClassFileExample.withoutMethod(original, "missing")));
    }

    /** The class loads and its methods compute what the bytecode says. */
    @Test
    void loadedClassRuns() throws Exception {
        assertEquals("answer()=42 add(2,3)=5 twice(3)=6", ClassFileExample.loadAndRun(2, 3));
    }

    /** Error path: parsing bytes that are not a class file fails with IllegalArgumentException. */
    @Test
    void garbageIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ClassFile.of().parse(new byte[] {1, 2, 3, 4}));
    }
}
