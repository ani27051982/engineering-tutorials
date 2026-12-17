package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.encapsulation.EncapsulationExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link EncapsulationExample}: deep reflection into java.base is denied by default,
 * the error explains which package is closed, and public / jdk.unsupported access still works.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EncapsulationExampleTest {

    @Test
    void trySetAccessibleReturnsFalse() {
        assertFalse(EncapsulationExample.canOpenStringInternals());
    }

    @Test
    void setAccessibleThrows() {
        assertEquals("InaccessibleObjectException", EncapsulationExample.setAccessibleOnStringInternals());
    }

    @Test
    void errorMessageNamesPackage() {
        assertTrue(EncapsulationExample.errorMessageNamesThePackage());
    }

    @Test
    void publicReflectionAndUnsafeStillWork() {
        assertEquals(4, EncapsulationExample.publicReflectionStillWorks());
        assertTrue(EncapsulationExample.unsafeStillReachable());
    }
}
