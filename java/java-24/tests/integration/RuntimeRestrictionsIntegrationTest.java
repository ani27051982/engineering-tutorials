package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.nativeaccess.NativeAccessExample;
import com.tutorials.java24.securitymanager.SecurityManagerExample;
import com.tutorials.java24.support.JavaLauncher;
import com.tutorials.java24.unsafewarnings.UnsafeMemoryAccessExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration tests for Java 24's "integrity by default" changes, each checked in a real child
 * JVM because they are decided at start-up by command-line switches:
 * <ul>
 *   <li>JEP 486: the Security Manager cannot be enabled at all;</li>
 *   <li>JEP 498: {@code sun.misc.Unsafe} memory access warns by default and can be denied;</li>
 *   <li>JEP 472: {@code System.loadLibrary} warns unless native access is enabled, and can be
 *       denied.</li>
 * </ul>
 * Together they show the migration path: run with the warnings, fix the code, then turn on
 * {@code deny} to make sure nothing is left.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class RuntimeRestrictionsIntegrationTest {

    @Test
    void securityManagerCannotBeAllowedOnTheCommandLine() {
        JavaLauncher.Result result = SecurityManagerExample.launchWithSecurityManagerAllowed();
        assertEquals(1, result.exitCode());
        assertTrue(result.allOutput().contains("Enabling a Security Manager is not supported"), result.allOutput());
    }

    @Test
    void unsafeMemoryAccessWarnsOnceByDefaultButStillWorks() {
        JavaLauncher.Result result = UnsafeMemoryAccessExample.runLegacy(null);
        assertEquals("read back 42", result.stdout().strip());
        assertTrue(result.stderr().contains("WARNING: A terminally deprecated method in sun.misc.Unsafe has been called"));
    }

    @Test
    void unsafeMemoryAccessCanBeAllowedQuietly() {
        JavaLauncher.Result result = UnsafeMemoryAccessExample.runLegacy("allow");
        assertEquals("read back 42", result.stdout().strip());
        assertFalse(result.stderr().contains("sun.misc.Unsafe"), result.stderr());
    }

    @Test
    void unsafeMemoryAccessCanBeDenied() {
        assertEquals("UnsupportedOperationException", UnsafeMemoryAccessExample.runLegacy("deny").stdout().strip());
    }

    @Test
    void loadLibraryWarnsInTheDefaultMode() {
        JavaLauncher.Result result = NativeAccessExample.runLoader(List.of());
        assertEquals(List.of("nativeAccessEnabled=false", "UnsatisfiedLinkError"), result.stdout().strip().lines().toList());
        assertTrue(NativeAccessExample.warned(result), result.stderr());
    }

    @Test
    void enablingNativeAccessRemovesTheWarning() {
        JavaLauncher.Result result = NativeAccessExample.runLoader(List.of("--enable-native-access=ALL-UNNAMED"));
        assertEquals(List.of("nativeAccessEnabled=true", "UnsatisfiedLinkError"), result.stdout().strip().lines().toList());
        assertFalse(NativeAccessExample.warned(result));
    }

    @Test
    void denyModeRefusesTheCallBeforeLookingForTheFile() {
        JavaLauncher.Result result = NativeAccessExample.runLoader(List.of("--illegal-native-access=deny"));
        assertEquals(List.of("nativeAccessEnabled=false", "IllegalCallerException"), result.stdout().strip().lines().toList());
    }
}
