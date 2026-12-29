package com.tutorials.java25.aotcache;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.IntStream;

/**
 * Ahead-of-time cache (Project Leyden) in Java 25: JEP 514 (AOT command-line ergonomics) and
 * JEP 515 (AOT method profiling), building on JEP 483 from Java 24 (AOT class loading and linking).
 *
 * <p>The problem: every JVM start loads, verifies and links the same classes again, and the JIT
 * relearns the same hot methods. An AOT cache, produced by a "training run", stores the loaded
 * and linked classes (JEP 483) and, since Java 25, method execution profiles (JEP 515), so the
 * next start and warm-up are faster. No code changes; it is all command line.
 *
 * <p>Java 24 needed two steps (record a configuration, then create the cache):
 * <pre>
 * java -XX:AOTMode=record -XX:AOTConfiguration=app.aotconf -cp app.jar App
 * java -XX:AOTMode=create -XX:AOTConfiguration=app.aotconf -XX:AOTCache=app.aot -cp app.jar
 * </pre>
 * JEP 514 adds a one-step shortcut that trains and creates in a single command:
 * <pre>
 * java -XX:AOTCacheOutput=app.aot -cp app.jar App      # training run + cache creation
 * java -XX:AOTCache=app.aot -cp app.jar App            # production run
 * </pre>
 * Rules: the class path must consist of JAR files (not directories) and must be the same in
 * training and production; the cache is specific to the JDK build. {@link TrainingApp} is the
 * tiny program the integration test trains on.
 *
 * @author Animesh Kumar Dubey
 */
public final class AotCacheExample {

    private AotCacheExample() {
    }

    /** The application the tests and the demo train an AOT cache for. */
    public static final class TrainingApp {

        private TrainingApp() {
        }

        /**
         * Does a little stream work (so lambdas and stream classes get loaded) and prints a result.
         *
         * @param args ignored
         */
        public static void main(String[] args) {
            int sum = IntStream.rangeClosed(1, 100).boxed().map(i -> i * 2).reduce(0, Integer::sum);
            System.out.println("sum=" + sum);
        }
    }

    /**
     * One-step training command (JEP 514).
     *
     * @param jar the application JAR
     * @param cache where to write the cache
     * @param mainClass class to run during training
     * @return java arguments (without the launcher)
     */
    public static List<String> oneStepTraining(Path jar, Path cache, String mainClass) {
        return List.of("-XX:AOTCacheOutput=" + cache, "-cp", jar.toString(), mainClass);
    }

    /**
     * Two-step training, step 1 (JEP 483, still supported): record a configuration.
     *
     * @param jar the application JAR
     * @param config where to write the configuration
     * @param mainClass class to run
     * @return java arguments
     */
    public static List<String> recordConfiguration(Path jar, Path config, String mainClass) {
        return List.of("-XX:AOTMode=record", "-XX:AOTConfiguration=" + config, "-cp", jar.toString(), mainClass);
    }

    /**
     * Two-step training, step 2: create the cache from the configuration (no main class).
     *
     * @param jar the application JAR
     * @param config the recorded configuration
     * @param cache where to write the cache
     * @return java arguments
     */
    public static List<String> createCache(Path jar, Path config, Path cache) {
        return List.of("-XX:AOTMode=create", "-XX:AOTConfiguration=" + config, "-XX:AOTCache=" + cache, "-cp", jar.toString());
    }

    /**
     * Production run with the cache. {@code -XX:AOTMode=on} makes the JVM fail instead of
     * starting without the cache when it is unusable, which is what a test wants.
     *
     * @param jar the application JAR (same class path as in training)
     * @param cache the cache
     * @param mainClass class to run
     * @return java arguments
     */
    public static List<String> runWithCache(Path jar, Path cache, String mainClass) {
        return List.of("-XX:AOTCache=" + cache, "-XX:AOTMode=on", "-cp", jar.toString(), mainClass);
    }

    /**
     * Packs compiled classes into a JAR (AOT caches require JARs on the class path).
     *
     * @param classesDir root of the compiled classes, e.g. target/classes
     * @param jar the JAR to write
     * @param classFiles class files relative to {@code classesDir}, e.g. "a/b/C.class"
     * @return the JAR path
     */
    public static Path writeJar(Path classesDir, Path jar, List<String> classFiles) {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            for (String classFile : classFiles) {
                out.putNextEntry(new JarEntry(classFile));
                out.write(Files.readAllBytes(classesDir.resolve(classFile)));
                out.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return jar;
    }

    /**
     * Prints the commands (relative paths, so the output is stable). The integration test runs them.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== AOT cache: one-step training (JEP 514) with method profiles (JEP 515) ==");
        Path jar = Path.of("app.jar");
        Path cache = Path.of("app.aot");
        Path config = Path.of("app.aotconf");
        String main = TrainingApp.class.getName();
        out.println("Java 25 one step : java " + String.join(" ", oneStepTraining(jar, cache, main)));
        out.println("Java 24 step 1   : java " + String.join(" ", recordConfiguration(jar, config, main)));
        out.println("Java 24 step 2   : java " + String.join(" ", createCache(jar, config, cache)));
        out.println("production       : java " + String.join(" ", runWithCache(jar, cache, main)));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
