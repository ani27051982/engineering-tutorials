package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java25.aotcache.AotCacheExample;
import com.tutorials.java25.jvmfeatures.JvmFeaturesExample;
import com.tutorials.java25.support.JavaLauncher;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests that start child JVMs with Java 25 switches: compact object headers
 * (JEP 519), generational Shenandoah (JEP 521) and the AOT cache workflows (JEPs 483, 514, 515).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmLaunchIntegrationTest {

    /** Class files of the training app inside target/classes. */
    private static final List<String> TRAINING_CLASSES = List.of(
            "com/tutorials/java25/aotcache/AotCacheExample$TrainingApp.class");

    @Test
    void compactObjectHeadersAreOffByDefault() {
        assertEquals("false", JvmFeaturesExample.compactHeaders(List.of()));
    }

    @Test
    void compactObjectHeadersNeedNoUnlockFlagInJava25() {
        JavaLauncher.Result result = JvmFeaturesExample.printFlags(List.of("-XX:+UseCompactObjectHeaders"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("true", JvmFeaturesExample.flagValue(result.stdout(), "UseCompactObjectHeaders").orElseThrow());
    }

    @Test
    void generationalShenandoahIsAProductMode() {
        Assumptions.assumeTrue(JvmFeaturesExample.shenandoahAvailable(), "this JDK build has no Shenandoah GC");
        // No -XX:+UnlockExperimentalVMOptions: in Java 25 the generational mode is a product feature.
        JavaLauncher.Result result = JvmFeaturesExample.printFlags(List.of("-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("generational", JvmFeaturesExample.flagValue(result.stdout(), "ShenandoahGCMode").orElseThrow());
    }

    @Test
    void oneStepAotCacheTrainingAndProductionRun(@TempDir Path dir) {
        Path jar = AotCacheExample.writeJar(Path.of("target", "classes"), dir.resolve("app.jar"), TRAINING_CLASSES);
        Path cache = dir.resolve("app.aot");
        String main = AotCacheExample.TrainingApp.class.getName();

        JavaLauncher.Result training = JavaLauncher.run(dir, AotCacheExample.oneStepTraining(jar, cache, main));
        assertEquals(0, training.exitCode(), training.allOutput());
        assertTrue(Files.isRegularFile(cache), "cache file written");

        // -Xlog:aot proves the cache was actually opened, not silently ignored.
        List<String> production = new java.util.ArrayList<>(List.of("-Xlog:aot"));
        production.addAll(AotCacheExample.runWithCache(jar, cache, main));
        JavaLauncher.Result run = JavaLauncher.run(dir, production);
        assertEquals(0, run.exitCode(), run.allOutput());
        assertTrue(run.stdout().contains("sum=10100"));
        assertTrue(run.stdout().contains("Opened AOT cache"), run.stdout());
    }

    @Test
    void twoStepAotWorkflowFromJava24StillWorks(@TempDir Path dir) {
        Path jar = AotCacheExample.writeJar(Path.of("target", "classes"), dir.resolve("app.jar"), TRAINING_CLASSES);
        Path config = dir.resolve("app.aotconf");
        Path cache = dir.resolve("app.aot");
        String main = AotCacheExample.TrainingApp.class.getName();
        assertEquals(0, JavaLauncher.run(dir, AotCacheExample.recordConfiguration(jar, config, main)).exitCode());
        assertEquals(0, JavaLauncher.run(dir, AotCacheExample.createCache(jar, config, cache)).exitCode());
        JavaLauncher.Result run = JavaLauncher.run(dir, AotCacheExample.runWithCache(jar, cache, main));
        assertEquals(0, run.exitCode(), run.allOutput());
        assertEquals("sum=10100", run.stdout().strip());
    }
}
