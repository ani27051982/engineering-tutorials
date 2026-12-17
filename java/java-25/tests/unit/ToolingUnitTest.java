package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java25.aotcache.AotCacheExample;
import com.tutorials.java25.jfr.MethodTimingExample;
import com.tutorials.java25.jvmfeatures.JvmFeaturesExample;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the JVM/tooling helpers that do not need a child JVM: JFR method timing (runs
 * in this JVM through the jdk.jfr API), the PrintFlagsFinal parser and the AOT command builders.
 * The child-JVM checks are in {@code integration.JvmLaunchIntegrationTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ToolingUnitTest {

    @Test
    void fibIsCorrect() {
        assertEquals(0, MethodTimingExample.fib(0));
        assertEquals(55, MethodTimingExample.fib(10));
    }

    @Test
    void methodTimingCountsEveryInvocation() {
        // fib(3) makes 5 invocations, so 4 top-level calls are 20 invocations.
        assertEquals(20, MethodTimingExample.timedInvocations(4, 3));
    }

    @Test
    void methodTraceEmitsOneEventPerCall() {
        assertEquals(1, MethodTimingExample.tracedCalls(1)); // fib(1) does not recurse
        assertEquals(15, MethodTimingExample.tracedCalls(5));
    }

    @Test
    void java25JfrEventTypesExist() {
        assertTrue(MethodTimingExample.hasEventType("jdk.MethodTiming"));
        assertTrue(MethodTimingExample.hasEventType("jdk.MethodTrace"));
        assertTrue(MethodTimingExample.hasEventType("jdk.CPUTimeSample"));
    }

    @Test
    void parsesPrintFlagsFinalLines() {
        String table = """
                [Global flags]
                     bool UseCompactObjectHeaders                  = true                           {product lp64_product} {command line}
                    ccstr ShenandoahGCMode                         = generational                   {product} {command line}
                """;
        assertEquals(Optional.of("true"), JvmFeaturesExample.flagValue(table, "UseCompactObjectHeaders"));
        assertEquals(Optional.of("generational"), JvmFeaturesExample.flagValue(table, "ShenandoahGCMode"));
        assertEquals(Optional.empty(), JvmFeaturesExample.flagValue(table, "NoSuchFlag"));
    }

    @Test
    void oneStepTrainingUsesAotCacheOutput() {
        assertEquals(List.of("-XX:AOTCacheOutput=app.aot", "-cp", "app.jar", "Main"),
                AotCacheExample.oneStepTraining(Path.of("app.jar"), Path.of("app.aot"), "Main"));
    }

    @Test
    void createStepHasNoMainClass() {
        List<String> create = AotCacheExample.createCache(Path.of("a.jar"), Path.of("a.conf"), Path.of("a.aot"));
        assertEquals("-XX:AOTMode=create", create.get(0));
        assertEquals("a.jar", create.get(create.size() - 1));
    }

    @Test
    void productionRunInsistsOnTheCache() {
        assertTrue(AotCacheExample.runWithCache(Path.of("a.jar"), Path.of("a.aot"), "Main").contains("-XX:AOTMode=on"));
    }
}
