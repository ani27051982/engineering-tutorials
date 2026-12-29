package com.tutorials.java24.aotcache;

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
 * Ahead-of-time class loading and linking (JEP 483, Java 24, first JEP of Project Leyden):
 * a training run records which classes the application loads; an AOT cache then stores them
 * already loaded and linked, so later starts skip that work (the JDK developers measured up to 42%
 * less start-up time, with Spring PetClinic among others; the gain depends on the application).
 *
 * <p>Workflow in Java 24 (three commands, all on the same JDK, same class path of JAR files):
 * <pre>
 * java -XX:AOTMode=record -XX:AOTConfiguration=app.aotconf -cp app.jar App   # 1. train
 * java -XX:AOTMode=create -XX:AOTConfiguration=app.aotconf -XX:AOTCache=app.aot -cp app.jar  # 2. create
 * java -XX:AOTCache=app.aot -cp app.jar App                                   # 3. run
 * </pre>
 * Java 25 (JEP 514) merges steps 1 and 2 into {@code -XX:AOTCacheOutput=app.aot}.
 * {@code -XX:AOTMode=on} in step 3 makes the JVM fail if the cache cannot be used, instead of
 * starting without it; good for tests.
 *
 * @author Animesh Kumar Dubey
 */
public final class AotCacheExample {

    private AotCacheExample() {
    }

    /** The tiny application the integration test trains a cache for. */
    public static final class TrainingApp {

        private TrainingApp() {
        }

        /**
         * Uses streams and lambdas so that a fair number of classes get loaded.
         *
         * @param args ignored
         */
        public static void main(String[] args) {
            int sum = IntStream.rangeClosed(1, 100).boxed().map(i -> i * 2).reduce(0, Integer::sum);
            System.out.println("sum=" + sum);
        }
    }

    /**
     * Step 1: training run that records an AOT configuration.
     *
     * @param jar application JAR
     * @param config configuration file to write
     * @param mainClass class to run
     * @return java arguments
     */
    public static List<String> recordConfiguration(Path jar, Path config, String mainClass) {
        return List.of("-XX:AOTMode=record", "-XX:AOTConfiguration=" + config, "-cp", jar.toString(), mainClass);
    }

    /**
     * Step 2: create the cache from the configuration (no main class; nothing is run).
     *
     * @param jar application JAR
     * @param config recorded configuration
     * @param cache cache file to write
     * @return java arguments
     */
    public static List<String> createCache(Path jar, Path config, Path cache) {
        return List.of("-XX:AOTMode=create", "-XX:AOTConfiguration=" + config, "-XX:AOTCache=" + cache, "-cp", jar.toString());
    }

    /**
     * Step 3: production run using the cache, failing if it cannot be used.
     *
     * @param jar application JAR
     * @param cache the cache
     * @param mainClass class to run
     * @return java arguments
     */
    public static List<String> runWithCache(Path jar, Path cache, String mainClass) {
        return List.of("-XX:AOTCache=" + cache, "-XX:AOTMode=on", "-cp", jar.toString(), mainClass);
    }

    /**
     * Packs class files into a JAR: AOT caches do not accept directories on the class path.
     *
     * @param classesDir root of the compiled classes
     * @param jar JAR to write
     * @param classFiles class files relative to classesDir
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
     * Prints the three commands (relative paths keep the output stable).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Ahead-of-time class loading and linking (JEP 483, Java 24) ==");
        Path jar = Path.of("app.jar");
        Path config = Path.of("app.aotconf");
        Path cache = Path.of("app.aot");
        String main = TrainingApp.class.getName();
        out.println("1. train : java " + String.join(" ", recordConfiguration(jar, config, main)));
        out.println("2. create: java " + String.join(" ", createCache(jar, config, cache)));
        out.println("3. run   : java " + String.join(" ", runWithCache(jar, cache, main)));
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
