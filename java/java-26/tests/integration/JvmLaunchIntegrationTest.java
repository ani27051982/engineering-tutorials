package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java26.aotcache.AotCacheAnyGcExample;
import com.tutorials.java26.finalfields.FinalFieldMutationExample;
import com.tutorials.java26.support.JavaLauncher;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests that start child JVMs with Java 26 switches: the final-field mutation modes
 * of JEP 500 and AOT caches used with ZGC (JEP 516).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmLaunchIntegrationTest {

    /** Class files of the training app inside target/classes. */
    private static final List<String> TRAINING_CLASSES = List.of(
            "com/tutorials/java26/aotcache/AotCacheAnyGcExample$TrainingApp.class");

    @Test
    void defaultModeWarnsButAllowsTheMutation() {
        JavaLauncher.Result result = FinalFieldMutationExample.runMutator(List.of());
        assertEquals(0, result.exitCode(), result.allOutput());
        assertTrue(result.stdout().startsWith("mutated to unsafe"), result.stdout());
        assertTrue(FinalFieldMutationExample.warned(result), result.stderr());
        assertTrue(result.stderr().contains("--enable-final-field-mutation"), "the warning names the fix");
    }

    @Test
    void enablingMutationForTheUnnamedModuleSilencesTheWarning() {
        JavaLauncher.Result result = FinalFieldMutationExample.runMutator(List.of("--enable-final-field-mutation=ALL-UNNAMED"));
        assertEquals(0, result.exitCode(), result.allOutput());
        assertTrue(result.stdout().startsWith("mutated to unsafe"));
        assertFalse(FinalFieldMutationExample.warned(result), result.stderr());
    }

    @Test
    void denyModeMakesFieldSetThrow() {
        JavaLauncher.Result result = FinalFieldMutationExample.runMutator(List.of("--illegal-final-field-mutation=deny"));
        assertEquals(0, result.exitCode(), result.allOutput());
        assertTrue(result.stdout().startsWith("IllegalAccessException"), result.stdout());
    }

    @Test
    void allowModeIsSilentLikeBeforeJava26() {
        JavaLauncher.Result result = FinalFieldMutationExample.runMutator(List.of("--illegal-final-field-mutation=allow"));
        assertEquals(0, result.exitCode(), result.allOutput());
        assertTrue(result.stdout().startsWith("mutated to unsafe"));
        assertFalse(FinalFieldMutationExample.warned(result), result.stderr());
    }

    @Test
    void aotCacheTrainedWithZgcIsUsedByZgc(@TempDir Path dir) {
        assumeZgc();
        trainAndRun(dir, List.of("-XX:+UseZGC"), List.of("-XX:+UseZGC"));
    }

    @Test
    void streamableCacheTrainedWithG1IsUsedByZgc(@TempDir Path dir) {
        assumeZgc();
        // The objects are GC-neutral, but the cache also records the compressed-oops setting and
        // ZGC never uses compressed oops. So G1 trains with them off, the way ZGC will run.
        List<String> training = new ArrayList<>(AotCacheAnyGcExample.forceStreamable());
        training.add("-XX:-UseCompressedOops");
        trainAndRun(dir, training, List.of("-XX:+UseZGC"));
    }

    @Test
    void cacheTrainedWithoutCompressedOopsIsUsedByZgc(@TempDir Path dir) {
        assumeZgc();
        trainAndRun(dir, List.of("-XX:-UseCompressedOops"), List.of("-XX:+UseZGC"));
    }

    private static void assumeZgc() {
        Assumptions.assumeTrue(JavaLauncher.run("-XX:+UseZGC", "-version").exitCode() == 0, "this JDK build has no ZGC");
    }

    /** Trains a cache with one set of GC options and runs the app with another, insisting on the cache. */
    private static void trainAndRun(Path dir, List<String> trainingGc, List<String> productionGc) {
        Path jar = AotCacheAnyGcExample.writeJar(Path.of("target", "classes"), dir.resolve("app.jar"), TRAINING_CLASSES);
        Path cache = dir.resolve("app.aot");
        String main = AotCacheAnyGcExample.TrainingApp.class.getName();

        JavaLauncher.Result training = JavaLauncher.run(dir, AotCacheAnyGcExample.train(trainingGc, jar, cache, main));
        assertEquals(0, training.exitCode(), training.allOutput());
        assertTrue(Files.isRegularFile(cache), "cache file written");

        // -XX:AOTMode=on (inside run(...)) makes the JVM exit with an error if the cache is unusable;
        // -Xlog:aot proves it was opened.
        List<String> production = new ArrayList<>(List.of("-Xlog:aot"));
        production.addAll(AotCacheAnyGcExample.run(productionGc, jar, cache, main));
        JavaLauncher.Result run = JavaLauncher.run(dir, production);
        assertEquals(0, run.exitCode(), run.allOutput());
        assertTrue(run.stdout().contains("sum=10100"), run.stdout());
        assertTrue(run.stdout().contains("Opened AOT cache"), run.stdout());
    }
}
