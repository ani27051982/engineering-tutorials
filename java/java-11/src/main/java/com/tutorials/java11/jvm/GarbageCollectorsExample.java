package com.tutorials.java11.jvm;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Java 11's two new (experimental) garbage collectors, shown by starting real JVMs.
 *
 * <ul>
 *   <li><b>Epsilon (JEP 318)</b>: a collector that allocates memory but never frees it. Useful
 *       for performance tests (no GC noise), very short-lived jobs and checking how much a piece
 *       of code allocates. When the heap is full the JVM stops with OutOfMemoryError.</li>
 *   <li><b>ZGC (JEP 333)</b>: a concurrent, low-latency collector with pauses that do not grow
 *       with the heap size. Linux/x64 only in Java 11.</li>
 * </ul>
 *
 * <p>Both are <i>experimental</i> in Java 11, so they need
 * {@code -XX:+UnlockExperimentalVMOptions} in front of {@code -XX:+UseEpsilonGC} or
 * {@code -XX:+UseZGC}; without it the JVM refuses to start. There is no Java API for choosing a
 * collector, so this example builds command lines and runs {@code samples/gc/AllocateGarbage.java}
 * (launched straight from source, another Java 11 feature) under each collector.
 *
 * <p>Status: JVM / tooling (experimental in Java 11).
 *
 * @author Animesh Kumar Dubey
 */
public final class GarbageCollectorsExample {

    /** Flag that has to come before any experimental option. */
    public static final String UNLOCK = "-XX:+UnlockExperimentalVMOptions";

    /** Sample program, relative to the java-11 module folder. */
    public static final Path SAMPLE = Path.of("samples", "gc", "AllocateGarbage.java");

    private GarbageCollectorsExample() {
    }

    /** JVM flags that select Epsilon, the no-op collector. */
    public static List<String> epsilonFlags() {
        return List.of(UNLOCK, "-XX:+UseEpsilonGC");
    }

    /** JVM flags that select ZGC. */
    public static List<String> zgcFlags() {
        return List.of(UNLOCK, "-XX:+UseZGC");
    }

    /**
     * Runs the allocation sample with a 64 MB heap and the given collector flags.
     *
     * @param moduleDir  the java-11 folder (the sample path is resolved against it)
     * @param gcFlags    collector flags, empty for the default collector (G1)
     * @param megabytes  how much garbage the sample allocates in total
     * @return the finished child process
     */
    public static JavaProcess.Result allocate(Path moduleDir, List<String> gcFlags, int megabytes) {
        List<String> args = new ArrayList<>();
        args.add("-Xmx64m"); // small heap, so 256 MB of garbage is 4x more than fits at once
        args.addAll(gcFlags);
        args.add(SAMPLE.toString()); // a .java file: the launcher compiles it in memory (JEP 330)
        args.add(Integer.toString(megabytes));
        return JavaProcess.run(moduleDir, args);
    }

    /** Short, stable description of how a run ended (used by the demo and the golden file). */
    public static String outcome(JavaProcess.Result result) {
        if (result.exitCode() == 0) {
            return "finished: " + result.stdout().trim();
        }
        // Epsilon reports heap exhaustion as "Terminating due to java.lang.OutOfMemoryError"
        // (on stdout in Java 11; check both streams). The exit code is left out on purpose: it is
        // non-zero, but its exact value is a JVM detail.
        if (result.stdout().contains("OutOfMemoryError") || result.stderr().contains("OutOfMemoryError")) {
            return "died with OutOfMemoryError";
        }
        return "failed with exit code " + result.exitCode();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[JVM / tooling] Epsilon (JEP 318) and ZGC (JEP 333), experimental in Java 11");
        out.println("Epsilon flags: " + String.join(" ", epsilonFlags()));
        out.println("ZGC flags:     " + String.join(" ", zgcFlags()));
        Path here = Path.of("").toAbsolutePath();
        if (!Files.exists(here.resolve(SAMPLE))) {
            // The demo is meant to run from the java-11 folder; say so instead of failing.
            out.println("(run from the java-11 folder to launch " + SAMPLE + ")");
            return;
        }
        out.println("256 MB of garbage, -Xmx64m, default GC (G1): " + outcome(allocate(here, List.of(), 256)));
        out.println("256 MB of garbage, -Xmx64m, Epsilon:         " + outcome(allocate(here, epsilonFlags(), 256)));
        out.println("Epsilon never reclaims memory, so the same program runs out of heap.");
    }

    /** Runs the demo on the console (from the java-11 folder). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
