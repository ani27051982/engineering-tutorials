package com.tutorials.java14.jvm;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Java 14's JVM features that are switched on with launcher flags, plus a helper that starts a
 * child JVM of the same JDK with them.
 *
 * <ul>
 *   <li><b>JEP 358, helpful NullPointerExceptions</b>: off by default in 14, enabled with
 *       {@code -XX:+ShowCodeDetailsInExceptionMessages} (on by default from Java 15). The
 *       {@code helpfulnpe} package shows the messages; the integration test runs the demo in a
 *       child JVM with the flag on and off.</li>
 *   <li><b>JEP 345, NUMA-aware memory allocation for G1</b>: {@code -XX:+UseNUMA} now also works
 *       with G1 (before 14 only the Parallel collector used it). On a machine without several NUMA
 *       nodes the flag is accepted and simply has nothing to do.</li>
 *   <li><b>JEP 364/365, ZGC on macOS and Windows</b>: the same experimental flags as on Linux
 *       ({@code -XX:+UnlockExperimentalVMOptions -XX:+UseZGC}), now on two more platforms.</li>
 * </ul>
 *
 * <p>Status: JVM / tooling.
 *
 * @author Animesh Kumar Dubey
 */
public final class JvmFeaturesExample {

    /** Flag that turns on JEP 358's detailed NPE messages in Java 14. */
    public static final String HELPFUL_NPE_ON = "-XX:+ShowCodeDetailsInExceptionMessages";

    /** Flag that turns them off (the Java 14 default). */
    public static final String HELPFUL_NPE_OFF = "-XX:-ShowCodeDetailsInExceptionMessages";

    private JvmFeaturesExample() {
    }

    /** Flags for G1 with NUMA-aware allocation (JEP 345). */
    public static List<String> g1NumaFlags() {
        return List.of("-XX:+UseG1GC", "-XX:+UseNUMA");
    }

    /** Flags for experimental ZGC, now also on macOS and Windows (JEP 364, 365). */
    public static List<String> zgcFlags() {
        return List.of("-XX:+UnlockExperimentalVMOptions", "-XX:+UseZGC");
    }

    /**
     * Starts {@code java <flags> -version} in {@code workDir} and returns the result; a JVM that
     * rejects a flag exits with a non-zero code.
     */
    public static JavaProcess.Result version(Path workDir, List<String> flags) {
        List<String> args = new ArrayList<>(flags);
        args.add("-version");
        return JavaProcess.run(workDir, args);
    }

    /** Prints the walkthrough: the command lines (the real runs are in the integration tests). */
    public static void demo(PrintStream out) {
        out.println("[JVM / tooling] Java 14: helpful NPEs (JEP 358), NUMA-aware G1 (JEP 345), ZGC on macOS/Windows (JEP 364/365)");
        out.println("helpful NPE messages on:  java " + HELPFUL_NPE_ON + " ...");
        out.println("G1 with NUMA:             java " + String.join(" ", g1NumaFlags()) + " ...");
        out.println("ZGC (any of the 3 OSes):  java " + String.join(" ", zgcFlags()) + " ...");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
