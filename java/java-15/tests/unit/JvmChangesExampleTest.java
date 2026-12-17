package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.jvmchanges.JvmChangesExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link JvmChangesExample}: in-process checks of Java 15 JVM defaults and removals.
 * (Checks that need a fresh JVM live in the integration suite.)
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JvmChangesExampleTest {

    @Test
    void biasedLockingIsOffByDefault() {
        assertEquals("false", JvmChangesExample.vmOption("UseBiasedLocking"));
    }

    @Test
    void helpfulNpeMessagesAreOnByDefault() {
        assertEquals("true", JvmChangesExample.vmOption("ShowCodeDetailsInExceptionMessages"));
    }

    @Test
    void unknownVmOptionIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> JvmChangesExample.vmOption("NoSuchFlagAnywhere"));
    }

    @Test
    void nashornIsGone() {
        assertFalse(JvmChangesExample.scriptEngineAvailable("nashorn"));
        assertFalse(JvmChangesExample.scriptEngineAvailable("javascript"));
        assertFalse(JvmChangesExample.systemModulePresent("jdk.scripting.nashorn"));
    }

    @Test
    void foreignMemoryIncubatorShips() {
        assertTrue(JvmChangesExample.systemModulePresent("jdk.incubator.foreign"));
        assertTrue(JvmChangesExample.systemModulePresent("java.base"));
    }

    @Test
    void javaCommandUsesRunningJdk() {
        List<String> command = JvmChangesExample.javaCommand("-version");
        assertTrue(command.get(0).startsWith(System.getProperty("java.home")));
        assertEquals("-version", command.get(1));
    }
}
