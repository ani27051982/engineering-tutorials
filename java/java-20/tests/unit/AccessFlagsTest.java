package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java20.accessflags.AccessFlags;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.ClassFileFormatVersion;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link AccessFlags}: {@code AccessFlag} sets for classes, methods and fields,
 * location-aware mask decoding and {@code ClassFileFormatVersion} (all new in Java 20).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AccessFlagsTest {

    @Test
    void nestedClassFlagsIncludeStatic() {
        assertEquals(Set.of("FINAL", "PUBLIC", "STATIC"), AccessFlags.classFlags(AccessFlags.Sample.class));
    }

    @Test
    void interfaceFlags() {
        assertEquals(Set.of("ABSTRACT", "INTERFACE", "PUBLIC"), AccessFlags.classFlags(Runnable.class));
    }

    @Test
    void varargsMethodHasTheVarargsFlag() throws Exception {
        assertEquals(Set.of("PUBLIC", "STATIC", "VARARGS"), AccessFlags.varargsMethodFlags());
    }

    @Test
    void volatileFieldHasTheVolatileFlag() throws Exception {
        assertEquals(Set.of("PUBLIC", "VOLATILE"), AccessFlags.volatileFieldFlags());
    }

    @Test
    void sameBitMeansDifferentFlagsPerLocation() {
        assertEquals(java.util.List.of("FIELD: [TRANSIENT]", "METHOD: [VARARGS]", "Modifier.toString: transient"),
                AccessFlags.sameBitTwoMeanings());
    }

    @Test
    void maskBitNotValidAtLocationIsRejected() {
        assertEquals("IllegalArgumentException", AccessFlags.invalidMaskForLocation());
        assertThrows(IllegalArgumentException.class,
                () -> AccessFlag.maskToAccessFlags(0x0100, AccessFlag.Location.FIELD));
    }

    @Test
    void sourceModifiersVersusClassFileOnlyFlags() {
        assertTrue(AccessFlag.FINAL.sourceModifier());
        assertEquals(false, AccessFlag.BRIDGE.sourceModifier());
        assertEquals(0x0040, AccessFlag.BRIDGE.mask());
    }

    @Test
    void classFileVersionsMapToMajorNumbers() {
        assertEquals(64, AccessFlags.majorOf(ClassFileFormatVersion.RELEASE_20));
        assertEquals(52, AccessFlags.majorOf(ClassFileFormatVersion.RELEASE_8));
        assertEquals(ClassFileFormatVersion.RELEASE_17, ClassFileFormatVersion.fromMajor(61));
        assertThrows(IllegalArgumentException.class, () -> ClassFileFormatVersion.fromMajor(10));
    }

    /** The sample class is a real class: its varargs method sums, its field starts at zero. */
    @Test
    void sampleClassBehaves() {
        assertEquals(6, AccessFlags.Sample.sum(1, 2, 3));
        assertEquals(0, AccessFlags.Sample.sum());
        assertEquals(0, new AccessFlags.Sample().counter);
        assertEquals(3, AccessFlags.Sample.LIMIT);
    }
}
