package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.jvm.JavaProcess;
import com.tutorials.java14.jvm.JvmFeaturesExample;
import com.tutorials.java14.removals.RemovalsExample;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for Java 14's JVM-level changes, with real child JVMs of the same JDK.
 *
 * <p>Helpful NPE messages, NUMA-aware G1 and the CMS removal are all controlled by launcher
 * flags, so each test starts {@code $JAVA_HOME/bin/java} through {@link JavaProcess} and checks
 * what the child printed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmFeaturesIntegrationTest {

    /** The java-14 folder: surefire runs the tests with it as the working directory. */
    private static final Path MODULE_DIR = Path.of("").toAbsolutePath();

    /** Runs the helpful-NPE demo in a child JVM with the given extra flags. */
    private static JavaProcess.Result runNpeDemo(Path work, String... flags) {
        List<String> args = new ArrayList<>();
        // target/classes also holds this module's preview classes: give the child the same flag.
        args.add("--enable-preview");
        args.addAll(List.of(flags));
        args.addAll(List.of("-cp", MODULE_DIR.resolve(Path.of("target", "classes")).toString(),
                "com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample"));
        return JavaProcess.run(work, args);
    }

    /** JEP 358 with the flag on: the child prints the detailed messages. */
    @Test
    void helpfulMessagesWithFlagOn(@TempDir Path work) {
        JavaProcess.Result result = runNpeDemo(work, JvmFeaturesExample.HELPFUL_NPE_ON);
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("Cannot read field \"name\" because \"order.customer\" is null"), result.stdout());
    }

    /** With the flag off, a JVM-raised NPE has no message at all. */
    @Test
    void noMessagesWithFlagOff(@TempDir Path work) {
        JavaProcess.Result result = runNpeDemo(work, JvmFeaturesExample.HELPFUL_NPE_OFF);
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("order.customer.name       -> null message"), result.stdout());
    }

    /**
     * The default: OFF in Java 14 exactly, ON from Java 15. The test reads the running version so
     * it states the rule for both (it runs on 14 in CI).
     */
    @Test
    void defaultDependsOnTheRelease(@TempDir Path work) {
        JavaProcess.Result result = runNpeDemo(work);
        boolean expectedOn = Runtime.version().feature() >= 15;
        assertTrue(result.stdout().contains("ShowCodeDetailsInExceptionMessages = " + expectedOn), result.stdout());
    }

    /**
     * JEP 363: in Java 14 the CMS flag is "obsolete": ignored with a warning, and the JVM still
     * starts. HotSpot later "expires" obsolete flags (JDK 15 already rejects this one as unrecognized and
     * refuses to start), so outside Java 14 the test accepts either outcome.
     */
    @Test
    void cmsFlagIsIgnoredWithAWarning(@TempDir Path work) {
        JavaProcess.Result result = JavaProcess.run(work, RemovalsExample.cmsLaunchArgs());
        boolean ignoredWithWarning = result.exitCode() == 0 && result.stderr().contains(RemovalsExample.expectedCmsWarning());
        if (Runtime.version().feature() == 14) {
            assertTrue(ignoredWithWarning, result.stderr());
        } else {
            boolean rejected = result.exitCode() != 0 && result.stderr().contains("Unrecognized VM option 'UseConcMarkSweepGC'");
            assertTrue(ignoredWithWarning || rejected, result.stderr());
        }
    }

    /** JEP 345: G1 accepts -XX:+UseNUMA (a no-op on machines with a single NUMA node). */
    @Test
    void g1AcceptsUseNuma(@TempDir Path work) {
        JavaProcess.Result result = JvmFeaturesExample.version(work, JvmFeaturesExample.g1NumaFlags());
        assertEquals(0, result.exitCode(), result.stderr());
    }

    /** ZGC starts with the experimental flags (Linux here; macOS and Windows are new in 14). */
    @Test
    void zgcStarts(@TempDir Path work) {
        JavaProcess.Result result = JvmFeaturesExample.version(work, JvmFeaturesExample.zgcFlags());
        assertEquals(0, result.exitCode(), result.stderr());
    }


    /** The varargs overload runs the same command as the list form. */
    @Test
    void varargsOverloadRunsTheChild(@TempDir Path work) {
        JavaProcess.Result result = JavaProcess.run(work, "-version");
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stderr().contains("version \"" + Runtime.version().feature()), result.stderr());
    }

    /** A working directory that does not exist means the child cannot start. */
    @Test
    void missingWorkingDirectoryIsAnUncheckedIoError(@TempDir Path work) {
        assertThrows(UncheckedIOException.class, () -> JavaProcess.run(work.resolve("missing"), List.of("-version")));
    }
}
