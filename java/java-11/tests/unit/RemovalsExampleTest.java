package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.removals.RemovalsExample;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RemovalsExample}: removed modules are gone, deprecations are visible.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RemovalsExampleTest {

    /** None of the Java EE / CORBA classes load without extra jars. */
    @Test
    void javaEeAndCorbaClassesAreGone() {
        for (String name : RemovalsExample.REMOVED_CLASSES) {
            assertFalse(RemovalsExample.isAvailable(name), name);
        }
    }

    /** Classes that stayed still load. */
    @Test
    void survivorsStillLoad() {
        assertTrue(RemovalsExample.isAvailable("javax.transaction.xa.XAResource"));
        assertTrue(RemovalsExample.isAvailable("java.sql.Connection"));
    }

    /** Modules: removed ones are absent, kept ones present. */
    @Test
    void modules() {
        assertFalse(RemovalsExample.hasModule("java.xml.bind"));
        assertFalse(RemovalsExample.hasModule("java.corba"));
        assertTrue(RemovalsExample.hasModule("java.net.http"));
    }

    /** Nashorn and Pack200 carry @Deprecated(forRemoval = true) in Java 11. */
    @Test
    void deprecatedForRemoval() {
        assertEquals(Optional.of(true), RemovalsExample.moduleDeprecatedForRemoval("jdk.scripting.nashorn"));
        assertEquals(Optional.of(true), RemovalsExample.classDeprecatedForRemoval("java.util.jar.Pack200"));
    }

    /** Not deprecated or missing gives empty. */
    @Test
    void notDeprecatedOrMissing() {
        assertEquals(Optional.empty(), RemovalsExample.classDeprecatedForRemoval("java.lang.String"));
        assertEquals(Optional.empty(), RemovalsExample.classDeprecatedForRemoval("no.such.Clazz"));
        assertEquals(Optional.empty(), RemovalsExample.moduleDeprecatedForRemoval("no.such.module"));
    }
}
