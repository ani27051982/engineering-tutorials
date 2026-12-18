package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.tutorials.java12.jvm.JavaProcess;
import com.tutorials.java12.jvm.JvmFeaturesExample;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration tests for Java 12's JVM features, with real child JVMs of the same JDK.
 *
 * <p>Shenandoah and the default CDS archive are optional parts of a JDK build, so those tests use
 * JUnit assumptions: they are reported as skipped (not passed) on a build that lacks them.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmFeaturesIntegrationTest {

    /** Shenandoah starts and runs a JVM when the build includes it. */
    @Test
    void shenandoahStartsWhenPresent() {
        assumeTrue(JvmFeaturesExample.shenandoahAvailable(), "this JDK build has no Shenandoah");
        List<String> flags = new ArrayList<>(JvmFeaturesExample.shenandoahFlags());
        flags.add("-XX:+PrintFlagsFinal");
        JavaProcess.Result result = JvmFeaturesExample.version(flags);
        assertEquals(0, result.exitCode());
        assertEquals(true, result.stdout().lines()
                .anyMatch(line -> line.contains("UseShenandoahGC") && line.contains("true")), "flag is active");
    }

    /** -Xshare:on (fail unless CDS works) succeeds with the shipped default archive. */
    @Test
    void defaultCdsArchiveIsUsable() {
        assumeTrue(JvmFeaturesExample.defaultCdsArchivePresent(), "this JDK build ships no classes.jsa");
        JavaProcess.Result result = JvmFeaturesExample.version(List.of("-Xshare:on"));
        assertEquals(0, result.exitCode(), result.stderr());
    }

    /** JEP 346's flag is accepted; a negative value is rejected by the JVM. */
    @Test
    void g1PeriodicGcIntervalFlag() {
        assertEquals(0, JvmFeaturesExample.version(List.of(JvmFeaturesExample.periodicGcFlag(1000))).exitCode());
        assertNotEquals(0, JvmFeaturesExample.version(List.of("-XX:G1PeriodicGCInterval=-1")).exitCode());
    }

    /** The varargs overload runs the same child JVM as the list form. */
    @Test
    void varargsOverloadRunsAChildJvm() {
        JavaProcess.Result result = JavaProcess.run(Path.of("."), "-version");
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stderr().contains("12"), result.stderr());
    }
}
