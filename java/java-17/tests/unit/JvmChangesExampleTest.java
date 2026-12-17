package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java17.jvmchanges.JvmChangesExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link JvmChangesExample}: the deprecations, removals and incubator modules of
 * Java 17 as seen through {@code @Deprecated} and the system module finder.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JvmChangesExampleTest {

    /** JEP 411: the Security Manager is deprecated for removal since 17. */
    @Test
    void securityManagerIsDeprecatedForRemoval() {
        assertEquals("forRemoval=true, since=17", JvmChangesExample.classDeprecation("java.lang.SecurityManager"));
        assertEquals("forRemoval=true, since=17", JvmChangesExample.methodDeprecation(System.class, "getSecurityManager"));
    }

    /** JEP 398: the Applet API is deprecated for removal. */
    @Test
    void appletIsDeprecatedForRemoval() {
        assertTrue(JvmChangesExample.classDeprecation("java.applet.Applet").startsWith("forRemoval=true"));
    }

    /** JEP 407: RMI Activation is gone, RMI itself is not. */
    @Test
    void rmiActivationIsRemovedButRmiStays() {
        assertEquals("removed", JvmChangesExample.classDeprecation("java.rmi.activation.Activatable"));
        assertEquals("not deprecated", JvmChangesExample.classDeprecation("java.rmi.Remote"));
    }

    /** Unknown classes and methods report "removed" rather than failing. */
    @Test
    void missingNamesReportRemoved() {
        assertEquals("removed", JvmChangesExample.classDeprecation("no.such.Type"));
        assertEquals("removed", JvmChangesExample.methodDeprecation(String.class, "noSuchMethod"));
        assertEquals("not deprecated", JvmChangesExample.methodDeprecation(String.class, "length"));
    }

    /**
     * JEP 410 removed jdk.aot (the jaotc tool); JEP 412/414 ship the foreign and vector incubators.
     * (The Graal modules jdk.internal.vm.compiler* may still exist in OpenJDK builds, so they are not checked.)
     */
    @Test
    void moduleChanges() {
        assertFalse(JvmChangesExample.systemModulePresent("jdk.aot"));
        assertTrue(JvmChangesExample.systemModulePresent("jdk.incubator.foreign"));
        assertTrue(JvmChangesExample.systemModulePresent("jdk.incubator.vector"));
        assertTrue(JvmChangesExample.systemModulePresent("java.rmi"));
    }
}
