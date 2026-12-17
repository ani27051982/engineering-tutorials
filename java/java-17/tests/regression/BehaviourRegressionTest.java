package regression;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java17.deserializationfilters.DeserializationFiltersExample;
import com.tutorials.java17.patternswitch.PatternSwitchExample;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Circle;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Rectangle;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Shape;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Square;
import java.io.ObjectInputFilter;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: named tests that pin behaviour Java 17 introduced or changed and that
 * is easy to break or to misremember. Each test name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** The default algorithm of RandomGenerator.getDefault() in JDK 17 is L32X64MixRandom. */
    @Test
    void defaultRandomGeneratorIsL32X64MixRandom() {
        assertEquals("L32X64MixRandom", RandomGeneratorFactory.getDefault().name());
        assertEquals("L32X64MixRandom", RandomGenerator.getDefault().getClass().getSimpleName());
    }

    /** Retrofitting Random onto RandomGenerator must not change its well-known seeded sequence. */
    @Test
    void legacyRandomSequenceIsUnchanged() {
        Random random = new Random(42);
        assertEquals(-1170105035, random.nextInt());
        assertEquals(234785527, random.nextInt());
        // RandomGenerator.of("Random") is the same legacy algorithm
        assertEquals(-1170105035, RandomGeneratorFactory.<Random>of("Random").create(42).nextInt());
    }

    /** Random, SplittableRandom and SecureRandom all implement the new interface. */
    @Test
    void legacyGeneratorsImplementRandomGenerator() {
        assertTrue(RandomGenerator.class.isAssignableFrom(Random.class));
        assertTrue(RandomGenerator.SplittableGenerator.class.isAssignableFrom(SplittableRandom.class));
        assertTrue(RandomGenerator.class.isAssignableFrom(java.security.SecureRandom.class));
    }

    /** nextInt(origin, bound) rejects an empty range rather than returning something odd. */
    @Test
    void boundedNextIntRejectsEmptyRange() {
        RandomGenerator g = RandomGeneratorFactory.of("L64X128MixRandom").create(1);
        assertThrows(IllegalArgumentException.class, () -> g.nextInt(5, 5));
        assertThrows(IllegalArgumentException.class, () -> g.nextInt(0));
    }

    /** HexFormat formats lower case by default and parses either case. */
    @Test
    void hexFormatIsLowerCaseByDefault() {
        assertEquals("cafe", HexFormat.of().formatHex(new byte[] {(byte) 0xCA, (byte) 0xFE}));
        assertArrayEquals(new byte[] {(byte) 0xCA, (byte) 0xFE}, HexFormat.of().parseHex("CaFe"));
    }

    /** HexFormat.parseHex needs an even number of digits. */
    @Test
    void hexFormatRejectsOddLength() {
        assertThrows(IllegalArgumentException.class, () -> HexFormat.of().parseHex("abc"));
    }

    /** JEP 403: setAccessible on JDK internals fails and there is no --illegal-access fallback. */
    @Test
    void setAccessibleOnJdkInternalsThrows() throws NoSuchFieldException {
        Field value = String.class.getDeclaredField("value");
        assertThrows(InaccessibleObjectException.class, () -> value.setAccessible(true));
        assertFalse(value.trySetAccessible());
    }

    /** JEP 409: the permitted subclasses are reported in declaration order of the permits clause. */
    @Test
    void permittedSubclassesKeepPermitsOrder() {
        assertArrayEquals(new Class<?>[] {Circle.class, Square.class, Rectangle.class},
                Shape.class.getPermittedSubclasses());
    }

    /** JEP 406 (preview): a pattern switch without case null still throws NullPointerException. */
    @Test
    void patternSwitchWithoutCaseNullThrowsNpe() {
        assertThrows(NullPointerException.class, () -> PatternSwitchExample.perimeter(null));
        assertEquals("null", PatternSwitchExample.classify(null));
    }

    /** JEP 406 (preview): the guarded case must keep winning over the unguarded one. */
    @Test
    void guardedCaseIsTestedBeforeUnguardedCase() {
        assertEquals("large integer 1000", PatternSwitchExample.classify(1000));
    }

    /** JEP 415: without a JVM-wide factory, the built-in one returns the stream's own filter. */
    @Test
    void builtInFilterFactoryPassesRequestedFilterThrough() {
        ObjectInputFilter limits = DeserializationFiltersExample.limits();
        assertEquals(limits, ObjectInputFilter.Config.getSerialFilterFactory().apply(null, limits));
        assertNull(ObjectInputFilter.Config.getSerialFilter());
    }

    /**
     * JEP 415: rejectUndecidedClass turns UNDECIDED into REJECTED for every class descriptor, but a
     * String is written as a plain string record (no class descriptor), so it never reaches a class
     * check: easy to misremember when writing allow-lists.
     */
    @Test
    void rejectUndecidedClassRejectsClassesButNotStrings() {
        ObjectInputFilter undecided = info -> ObjectInputFilter.Status.UNDECIDED;
        ObjectInputFilter strict = ObjectInputFilter.rejectUndecidedClass(undecided);
        assertEquals("rejected", DeserializationFiltersExample.readWith(
                DeserializationFiltersExample.serialize(new DeserializationFiltersExample.Note("n")), strict));
        assertEquals("ok: String", DeserializationFiltersExample.readWith(
                DeserializationFiltersExample.serialize("text"), strict));
    }

    /** Map.Entry.copyOf of an already-unmodifiable entry may return it unchanged. */
    @Test
    void mapEntryCopyOfIsUnmodifiable() {
        Map.Entry<String, Integer> copy = Map.Entry.copyOf(new java.util.AbstractMap.SimpleEntry<>("a", 1));
        assertThrows(UnsupportedOperationException.class, () -> copy.setValue(2));
        assertEquals(Map.entry("a", 1), copy);
    }

    /** JEP 407: the java.rmi.activation package no longer exists. */
    @Test
    void rmiActivationPackageIsGone() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("java.rmi.activation.ActivationGroup"));
    }

    /** JEP 411: SecurityManager is deprecated for removal since 17. */
    @Test
    @SuppressWarnings("removal")
    void securityManagerIsDeprecatedForRemoval() {
        Deprecated deprecated = SecurityManager.class.getAnnotation(Deprecated.class);
        assertTrue(deprecated.forRemoval());
        assertEquals("17", deprecated.since());
    }
}
