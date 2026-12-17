package unit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.jvmchanges.JvmChangesExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link JvmChangesExample}: the incubator and tooling modules that ship with Java 16.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JvmChangesExampleTest {

    @Test
    void incubatorModulesShipButAreNotResolvedByDefault() {
        assertTrue(JvmChangesExample.systemModulePresent("jdk.incubator.vector"));
        assertTrue(JvmChangesExample.systemModulePresent("jdk.incubator.foreign"));
        // Not in the boot layer unless --add-modules is given: incubator code must opt in.
        assertFalse(ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent());
    }

    @Test
    void unknownModuleIsAbsent() {
        assertFalse(JvmChangesExample.systemModulePresent("no.such.module"));
    }

    @Test
    void javacIsAvailableInProcess() {
        assertTrue(JvmChangesExample.tool("javac").isPresent());
        assertFalse(JvmChangesExample.tool("no-such-tool").isPresent());
    }
}
