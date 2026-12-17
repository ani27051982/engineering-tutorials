package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java21.generationalzgc.GenerationalZgcExample;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Processes;

/**
 * Integration tests for the JVM-only features of Java 21, checked by starting real child JVMs:
 * generational ZGC (JEP 439) and the dynamic agent loading switch (JEP 451).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmFeaturesIntegrationTest {

    /** Compiled main classes; the child JVM runs the probe from here. */
    private static final String CLASSES = Path.of("target", "classes").toString();

    private static final String PROBE = GenerationalZgcExample.class.getName();

    /** In Java 21 generational ZGC is opt-in: -XX:+UseZGC -XX:+ZGenerational in a child JVM must expose the minor-cycle collector. */
    @Test
    void zgenerationalFlagSelectsGenerationalZgc() throws Exception {
        Processes.Result result = Processes.run(Processes.javaCommand(
                "-XX:+UseZGC", "-XX:+ZGenerational", "-cp", CLASSES, PROBE, "--probe"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().endsWith("generational ZGC\n"), result.stdout());
        assertTrue(result.stdout().contains("ZGC Minor Cycles"), result.stdout());
    }

    /** In Java 21 plain -XX:+UseZGC is still the old single-generation mode (it flips in Java 23). */
    @Test
    void plainZgcIsNonGenerationalInJava21() throws Exception {
        Processes.Result result = Processes.run(Processes.javaCommand(
                "-XX:+UseZGC", "-cp", CLASSES, PROBE, "--probe"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().endsWith("non-generational ZGC\n"), result.stdout());
    }

    /**
     * JEP 451: agents loaded into a running JVM now print a warning; the switch
     * {@code EnableDynamicAgentLoading} exists and still defaults to true in Java 21.
     */
    @Test
    void dynamicAgentLoadingFlagExistsAndDefaultsToTrue() throws Exception {
        Processes.Result result = Processes.run(Processes.javaCommand("-XX:+PrintFlagsFinal", "-version"));
        assertEquals(0, result.exitCode(), result.stderr());
        String line = result.stdout().lines()
                .filter(l -> l.contains(" EnableDynamicAgentLoading "))
                .findFirst().orElseThrow();
        assertTrue(line.contains("= true"), line);
    }
}
