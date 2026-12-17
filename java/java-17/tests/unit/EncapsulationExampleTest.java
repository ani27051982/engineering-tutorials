package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java17.encapsulation.EncapsulationExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link EncapsulationExample} (JEP 403): what reflection may and may not reach in
 * the JDK's own modules from code on the class path.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EncapsulationExampleTest {

    /** Deep reflection into java.lang.String fails: the package is exported but not opened. */
    @Test
    void stringInternalsAreClosed() {
        assertEquals("InaccessibleObjectException", EncapsulationExample.reflectIntoString());
        assertFalse(EncapsulationExample.isOpenToUs(Object.class, "java.lang"));
    }

    /** jdk.unsupported deliberately stays open, so sun.misc.Unsafe is still reachable. */
    @Test
    void jdkUnsupportedStaysOpen() throws ClassNotFoundException {
        assertTrue(EncapsulationExample.isOpenToUs(Class.forName("sun.misc.Unsafe"), "sun.misc"));
    }

    /** Our own unnamed module is open to itself (every package of the class path is). */
    @Test
    void ourOwnPackagesAreOpen() {
        assertTrue(EncapsulationExample.isOpenToUs(EncapsulationExample.class,
                EncapsulationExample.class.getPackageName()));
    }

    /** Internal packages such as sun.nio.ch are not even exported. */
    @Test
    void internalPackagesAreNotExported() {
        assertFalse(Object.class.getModule().isExported("sun.nio.ch"));
        assertFalse(Object.class.getModule().isExported("jdk.internal.misc"));
    }
}
