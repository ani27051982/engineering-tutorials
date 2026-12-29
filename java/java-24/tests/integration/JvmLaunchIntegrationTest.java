package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.aotcache.AotCacheExample;
import com.tutorials.java24.jvmfeatures.JvmFeaturesExample;
import com.tutorials.java24.support.JavaLauncher;
import com.tutorials.java24.virtualthreads.SynchronizedVirtualThreadsExample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests that start child JVMs with Java 24 switches, because these features exist only
 * in the JVM and not in any API: the AOT cache workflow (JEP 483), compact object headers
 * (JEP 450, experimental), the removal of non-generational ZGC (JEP 490), generational Shenandoah
 * (JEP 404, experimental) and virtual threads that no longer pin inside {@code synchronized}
 * (JEP 491).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmLaunchIntegrationTest {

    /** Class files of the training app inside target/classes (the AOT cache needs a JAR). */
    private static final List<String> TRAINING_CLASSES = List.of(
            "com/tutorials/java24/aotcache/AotCacheExample$TrainingApp.class");

    @Test
    void threeStepAotCacheWorkflow(@TempDir Path dir) {
        Path jar = AotCacheExample.writeJar(Path.of("target", "classes"), dir.resolve("app.jar"), TRAINING_CLASSES);
        Path config = dir.resolve("app.aotconf");
        Path cache = dir.resolve("app.aot");
        String main = AotCacheExample.TrainingApp.class.getName();

        // 1. training run: the application runs normally and the JVM records what it loaded.
        JavaLauncher.Result training = JavaLauncher.run(dir, AotCacheExample.recordConfiguration(jar, config, main));
        assertEquals(0, training.exitCode(), training.allOutput());
        assertTrue(Files.isRegularFile(config), "configuration recorded");

        // 2. create the cache from the configuration (no application code runs here).
        JavaLauncher.Result create = JavaLauncher.run(dir, AotCacheExample.createCache(jar, config, cache));
        assertEquals(0, create.exitCode(), create.allOutput());
        assertTrue(Files.isRegularFile(cache), "cache written");

        // 3. production run with the cache; AOTMode=on fails the start if the cache is unusable.
        JavaLauncher.Result run = JavaLauncher.run(dir, AotCacheExample.runWithCache(jar, cache, main));
        assertEquals(0, run.exitCode(), run.allOutput());
        assertEquals("sum=10100", run.stdout().strip());
    }

    @Test
    void aotModeOnFailsWhenTheCacheIsMissing(@TempDir Path dir) {
        Path jar = AotCacheExample.writeJar(Path.of("target", "classes"), dir.resolve("app.jar"), TRAINING_CLASSES);
        JavaLauncher.Result run = JavaLauncher.run(dir,
                AotCacheExample.runWithCache(jar, dir.resolve("missing.aot"), AotCacheExample.TrainingApp.class.getName()));
        assertTrue(run.exitCode() != 0, "AOTMode=on must refuse to start without a usable cache");
    }

    @Test
    void compactObjectHeadersAreOffByDefaultAndCanBeSwitchedOn() {
        assertEquals("false", JvmFeaturesExample.compactHeaders(false));
        assertEquals("true", JvmFeaturesExample.compactHeaders(true));
    }

    @Test
    void nonGenerationalZgcIsGone() {
        JavaLauncher.Result result = JvmFeaturesExample.zgcNonGenerational();
        // The JVM starts (exit 0) but ignores the obsolete switch and says so.
        assertEquals(0, result.exitCode(), result.allOutput());
        assertTrue(result.stderr().contains("Ignoring option ZGenerational"), result.stderr());
    }

    @Test
    void generationalShenandoahCanBeSelected() {
        Assumptions.assumeTrue(JvmFeaturesExample.shenandoahAvailable(), "this JDK build has no Shenandoah GC");
        // Experimental in Java 24 (JEP 404), so it needs the unlock switch; product in 25.
        JavaLauncher.Result result = JvmFeaturesExample.printFlags(List.of(
                "-XX:+UnlockExperimentalVMOptions", "-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational"));
        assertEquals(0, result.exitCode(), result.allOutput());
        assertEquals("generational", JvmFeaturesExample.flagValue(result.stdout(), "ShenandoahGCMode").orElseThrow());
    }

    @Test
    void blockingInsideSynchronizedDoesNotPinTheOnlyCarrier() {
        // 16 virtual threads each sleep 200 ms inside their own monitor, on ONE carrier thread.
        // Pinned (Java 21-23) that is ~3200 ms; unpinned the sleeps overlap and it takes ~200 ms.
        long elapsed = SynchronizedVirtualThreadsExample.probeWithOneCarrier();
        long serial = (long) SynchronizedVirtualThreadsExample.THREADS * SynchronizedVirtualThreadsExample.SLEEP_MILLIS;
        // Pinned sleeps cannot overlap at all, so anything below the serial time proves unmounting.
        assertTrue(elapsed < serial, "expected overlap, took " + elapsed + " ms (pinned would be ~" + serial + ")");
    }

    @Test
    void childJvmSeesTheSameJavaHome() {
        List<String> args = new ArrayList<>(List.of("-XshowSettings:properties", "-version"));
        JavaLauncher.Result result = JavaLauncher.run(args.toArray(String[]::new));
        assertTrue(result.stderr().contains("java.home = " + System.getProperty("java.home")), "same JDK for child JVMs");
    }
}
