package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.aotcache.AotCacheExample;
import com.tutorials.java24.jvmfeatures.JvmFeaturesExample;
import com.tutorials.java24.nativeaccess.NativeAccessExample;
import com.tutorials.java24.support.JavaLauncher;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the helpers behind the JVM/tooling features of Java 24: the AOT cache command
 * lines (JEP 483), the {@code -XX:+PrintFlagsFinal} parser used for compact object headers
 * (JEP 450), the JNI warning detector (JEP 472) and the child-JVM launcher itself. Nothing here
 * starts a JVM except the launcher smoke test; the real launches are integration tests.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ToolingUnitTest {

    private static final Path JAR = Path.of("app.jar");

    @Test
    void trainingRunRecordsAConfiguration() {
        assertEquals(List.of("-XX:AOTMode=record", "-XX:AOTConfiguration=app.aotconf", "-cp", "app.jar", "Main"),
                AotCacheExample.recordConfiguration(JAR, Path.of("app.aotconf"), "Main"));
    }

    @Test
    void createStepNeedsNoMainClass() {
        // The create step does not run the application: it only reads the recorded configuration.
        List<String> create = AotCacheExample.createCache(JAR, Path.of("app.aotconf"), Path.of("app.aot"));
        assertTrue(create.contains("-XX:AOTMode=create"));
        assertEquals("app.jar", create.getLast());
    }

    @Test
    void productionRunInsistsOnTheCache() {
        // AOTMode=on turns "start without the cache" into a start-up error, good for tests and CI.
        assertTrue(AotCacheExample.runWithCache(JAR, Path.of("app.aot"), "Main").contains("-XX:AOTMode=on"));
    }

    @Test
    void parsesPrintFlagsFinalLines() {
        String output = """
                     bool UseCompactObjectHeaders                  = true                           {product} {command line}
                     bool UseZGC                                   = false                          {product} {default}
                """;
        assertEquals(Optional.of("true"), JvmFeaturesExample.flagValue(output, "UseCompactObjectHeaders"));
        assertEquals(Optional.of("false"), JvmFeaturesExample.flagValue(output, "UseZGC"));
        assertEquals(Optional.empty(), JvmFeaturesExample.flagValue(output, "NoSuchFlag"));
    }

    @Test
    void detectsTheRestrictedMethodWarning() {
        JavaLauncher.Result warned = new JavaLauncher.Result(0, "",
                "WARNING: A restricted method in java.lang.System has been called\nWARNING: ...");
        JavaLauncher.Result quiet = new JavaLauncher.Result(0, "UnsatisfiedLinkError", "");
        assertTrue(NativeAccessExample.warned(warned));
        assertFalse(NativeAccessExample.warned(quiet));
    }

    @Test
    void launcherUsesTheRunningJdk() {
        assertTrue(Path.of(JavaLauncher.javaExecutable()).startsWith(Path.of(System.getProperty("java.home"))));
        JavaLauncher.Result result = JavaLauncher.run("-version");
        assertEquals(0, result.exitCode());
        // java -version prints to stderr; the feature number must be this JDK's.
        assertTrue(result.stderr().contains("\"" + Runtime.version().feature()), result.stderr());
    }
}
