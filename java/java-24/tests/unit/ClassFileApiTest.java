package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.classfile.ClassFileApiExample;
import java.lang.classfile.ClassFile;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ClassFileApiExample} (JEP 484, standard in Java 24): generating a class
 * from scratch, loading and calling it, parsing an existing class and transforming one.
 *
 * <p>The Class-File API lives in {@code java.lang.classfile}; before Java 24 the JDK itself used an
 * internal copy of ASM, and frameworks had to ship ASM and upgrade it for every new class-file
 * version.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ClassFileApiTest {

    private static final Class<?>[] TWO_INTS = {int.class, int.class};

    @Test
    void generatedClassHasTheThreeMethodsWeBuilt() {
        assertEquals(List.of("<init> ()V", "add (II)I", "greet (Ljava/lang/String;)Ljava/lang/String;"),
                ClassFileApiExample.methodsOf(ClassFileApiExample.buildCalculatorClass()));
    }

    @Test
    void generatedAddReallyAdds() throws Exception {
        byte[] bytes = ClassFileApiExample.buildCalculatorClass();
        assertEquals(5, ClassFileApiExample.callStatic(bytes, ClassFileApiExample.GENERATED_CLASS, "add", TWO_INTS, 2, 3));
        // Plain int arithmetic: iadd wraps around on overflow exactly like Java source code.
        assertEquals(Integer.MIN_VALUE,
                ClassFileApiExample.callStatic(bytes, ClassFileApiExample.GENERATED_CLASS, "add", TWO_INTS, Integer.MAX_VALUE, 1));
    }

    @Test
    void generatedGreetConcatenates() throws Exception {
        assertEquals("Hello, test", ClassFileApiExample.callStatic(ClassFileApiExample.buildCalculatorClass(),
                ClassFileApiExample.GENERATED_CLASS, "greet", new Class<?>[] {String.class}, "test"));
    }

    @Test
    void generatedClassUsesTheCurrentClassFileVersion() {
        // ClassFile.of() writes the latest version the running JDK supports (68 = Java 24).
        assertEquals(ClassFile.latestMajorVersion(), ClassFileApiExample.majorVersion(ClassFileApiExample.buildCalculatorClass()));
        assertTrue(ClassFile.latestMajorVersion() >= ClassFile.JAVA_24_VERSION);
    }

    @Test
    void droppingAMethodRemovesOnlyThatMethod() throws Exception {
        byte[] trimmed = ClassFileApiExample.dropMethod(ClassFileApiExample.buildCalculatorClass(), "greet");
        assertEquals(List.of("<init> ()V", "add (II)I"), ClassFileApiExample.methodsOf(trimmed));
        assertThrows(NoSuchMethodException.class, () -> ClassFileApiExample.callStatic(trimmed,
                ClassFileApiExample.GENERATED_CLASS, "greet", new Class<?>[] {String.class}, "x"));
    }

    @Test
    void droppingAnUnknownMethodChangesNothing() {
        byte[] original = ClassFileApiExample.buildCalculatorClass();
        assertEquals(ClassFileApiExample.methodsOf(original),
                ClassFileApiExample.methodsOf(ClassFileApiExample.dropMethod(original, "noSuchMethod")));
    }

    @Test
    void parsesClassesOfTheRunningJdk() {
        List<String> names = ClassFileApiExample.methodsOf(ClassFileApiExample.bytesOf(Record.class)).stream()
                .map(s -> s.split(" ")[0]).sorted().toList();
        assertEquals(List.of("<init>", "equals", "hashCode", "toString"), names);
    }

    @Test
    void garbageBytesAreRejected() {
        // Parsing is lazy, but the magic number is checked straight away.
        assertThrows(IllegalArgumentException.class, () -> ClassFileApiExample.methodsOf(new byte[] {1, 2, 3, 4}));
    }

    /** A class generated at run time (here a lambda's hidden class) has no class file to read. */
    @Test
    void bytesOfRejectsAClassWithoutAClassFile() {
        Runnable lambda = () -> { };
        assertThrows(IllegalArgumentException.class, () -> ClassFileApiExample.bytesOf(lambda.getClass()));
    }
}
