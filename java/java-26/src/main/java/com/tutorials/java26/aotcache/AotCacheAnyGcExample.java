package com.tutorials.java26.aotcache;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.IntStream;

/**
 * Ahead-of-time object caching with any garbage collector (JEP 516, Java 26), the next step of
 * Project Leyden after AOT class loading and linking (JEP 483, Java 24), the one-step training
 * command (JEP 514, Java 25) and method profiles (JEP 515, Java 25).
 *
 * <p>The problem it solves: an AOT cache also stores Java <em>objects</em> created at start-up
 * (for example the {@code String}s and {@code Class} mirrors of the cached classes). Until Java
 * 25 those objects were stored as a memory image in G1's heap layout and mapped straight into
 * the heap, which only works for collectors that share that layout. With ZGC, the low-latency
 * collector, the objects could not be used, so ZGC users lost part of the start-up gain.
 *
 * <p>Java 26 adds a second, GC-neutral "streamable" format: objects are loaded one by one, by a
 * background thread, into whatever heap the production JVM uses. The JVM picks the format at
 * training time, so there is still nothing to change in code:
 * <ul>
 *   <li>training with {@code -XX:+UseZGC}, with {@code -XX:-UseCompressedOops}, or with a heap
 *       over 32 GB writes the streamable format;</li>
 *   <li>otherwise the mapped (G1-friendly) format is written, as before;</li>
 *   <li>{@code -XX:+UnlockDiagnosticVMOptions -XX:+AOTStreamableObjects} forces streaming.</li>
 * </ul>
 * Commands (JEP 514 one-step training):
 * <pre>
 * java -XX:+UseZGC -XX:AOTCacheOutput=app.aot -cp app.jar App   # train with ZGC
 * java -XX:+UseZGC -XX:AOTCache=app.aot -cp app.jar App          # run with ZGC, objects streamed
 * </pre>
 * The integration test trains and runs real caches in child JVMs. The rules from Java 24/25 still
 * hold: JAR files only on the class path, the same class path in training and production, and a
 * cache works only with the JDK build that created it.
 *
 * @author Animesh Kumar Dubey
 */
public final class AotCacheAnyGcExample {

    private AotCacheAnyGcExample() {
    }

    /** The application the tests and the demo train an AOT cache for. */
    public static final class TrainingApp {

        private TrainingApp() {
        }

        /**
         * Does a little stream and string work (so lambdas, stream classes and some objects get
         * created) and prints a result.
         *
         * @param args ignored
         */
        public static void main(String[] args) {
            int sum = IntStream.rangeClosed(1, 100).boxed().map(i -> i * 2).reduce(0, Integer::sum);
            System.out.println("sum=" + sum);
        }
    }

    /**
     * One-step training command with an explicit collector.
     *
     * @param gcOptions e.g. {@code ["-XX:+UseZGC"]}
     * @param jar the application JAR
     * @param cache where to write the cache
     * @param mainClass class to run during training
     * @return java arguments (without the launcher)
     */
    public static List<String> train(List<String> gcOptions, Path jar, Path cache, String mainClass) {
        List<String> args = new ArrayList<>(gcOptions);
        args.addAll(List.of("-XX:AOTCacheOutput=" + cache, "-cp", jar.toString(), mainClass));
        return args;
    }

    /**
     * Production run with the cache. {@code -XX:AOTMode=on} makes the JVM fail if the cache
     * cannot be used, instead of silently starting without it, which is what a test wants.
     *
     * @param gcOptions e.g. {@code ["-XX:+UseZGC"]}
     * @param jar the application JAR (same class path as in training)
     * @param cache the cache
     * @param mainClass class to run
     * @return java arguments
     */
    public static List<String> run(List<String> gcOptions, Path jar, Path cache, String mainClass) {
        List<String> args = new ArrayList<>(gcOptions);
        args.addAll(List.of("-XX:AOTCache=" + cache, "-XX:AOTMode=on", "-cp", jar.toString(), mainClass));
        return args;
    }

    /**
     * Options that force the streamable format while training with the default collector (G1).
     * A cache is only used when the compressed-oops setting matches, so to run the result with
     * ZGC (which has no compressed oops) train with {@code -XX:-UseCompressedOops} too.
     *
     * @return the diagnostic options
     */
    public static List<String> forceStreamable() {
        return List.of("-XX:+UnlockDiagnosticVMOptions", "-XX:+AOTStreamableObjects");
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
        out.println("== AOT object caching with any GC (JEP 516, Java 26) ==");
        Path jar = Path.of("app.jar");
        Path cache = Path.of("app.aot");
        String main = TrainingApp.class.getName();
        List<String> zgc = List.of("-XX:+UseZGC");
        out.println("train with ZGC (streamable) : java " + String.join(" ", train(zgc, jar, cache, main)));
        out.println("run with ZGC                : java " + String.join(" ", run(zgc, jar, cache, main)));
        List<String> g1Streamable = new ArrayList<>(forceStreamable());
        out.println("train with G1, force stream : java " + String.join(" ", train(g1Streamable, jar, cache, main)));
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
