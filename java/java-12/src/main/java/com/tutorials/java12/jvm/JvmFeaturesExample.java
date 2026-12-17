package com.tutorials.java12.jvm;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The JVM-level features of Java 12, shown by starting real JVMs with the matching flags.
 *
 * <ul>
 *   <li><b>JEP 189, Shenandoah (experimental)</b>: a concurrent, low-pause collector from Red Hat
 *       that compacts the heap while the application runs. Enabled with
 *       {@code -XX:+UnlockExperimentalVMOptions -XX:+UseShenandoahGC}. Some JDK builds (notably
 *       Oracle's) leave it out, so the tests check for it before relying on it.</li>
 *   <li><b>JEP 341, default CDS archives</b>: the JDK now ships a pre-built Class Data Sharing
 *       archive ({@code lib/server/classes.jsa}) of the core JDK classes, so start-up is faster
 *       out of the box without running {@code -Xshare:dump} first. {@code -Xshare:on} makes the JVM
 *       fail if the archive cannot be used; {@code -Xshare:off} disables it.</li>
 *   <li><b>JEP 346, promptly return unused committed memory from G1</b>: with
 *       {@code -XX:G1PeriodicGCInterval=<ms>} G1 runs a periodic concurrent cycle while the
 *       application is idle and gives unused heap back to the operating system.</li>
 *   <li><b>JEP 344, abortable mixed collections for G1</b>: G1 splits a mixed collection into a
 *       mandatory and an optional part so it can stop early and meet the pause-time goal. Fully
 *       automatic, no flag, no code.</li>
 *   <li><b>JEP 230, microbenchmark suite</b> and <b>JEP 340, one AArch64 port</b>: changes to the
 *       JDK source tree and build only; nothing to call from Java.</li>
 * </ul>
 *
 * <p>Status: JVM / tooling.
 *
 * @author Animesh Kumar Dubey
 */
public final class JvmFeaturesExample {

    /** Flag that has to come before any experimental option. */
    public static final String UNLOCK = "-XX:+UnlockExperimentalVMOptions";

    private JvmFeaturesExample() {
    }

    /** Flags that select Shenandoah in Java 12. */
    public static List<String> shenandoahFlags() {
        return List.of(UNLOCK, "-XX:+UseShenandoahGC");
    }

    /** Flag that makes G1 return idle memory every {@code millis} milliseconds (JEP 346). */
    public static String periodicGcFlag(long millis) {
        if (millis < 0) {
            throw new IllegalArgumentException("interval must be >= 0, was " + millis);
        }
        return "-XX:G1PeriodicGCInterval=" + millis;
    }

    /** Where the default CDS archive of the running JDK lives (it may be missing in some builds). */
    public static Path defaultCdsArchive() {
        return Path.of(System.getProperty("java.home"), "lib", "server", "classes.jsa");
    }

    /** Runs {@code java <flags> -version} with the current JDK and returns the result. */
    public static JavaProcess.Result version(List<String> flags) {
        List<String> args = new ArrayList<>(flags);
        args.add("-version");
        return JavaProcess.run(Path.of("").toAbsolutePath(), args);
    }

    /** True when this JDK build includes Shenandoah. */
    public static boolean shenandoahAvailable() {
        return version(shenandoahFlags()).exitCode() == 0;
    }

    /** True when this JDK ships the default CDS archive file. */
    public static boolean defaultCdsArchivePresent() {
        return Files.isRegularFile(defaultCdsArchive());
    }

    /** Prints the walkthrough; only facts that are the same on every Java 12 build are printed. */
    public static void demo(PrintStream out) {
        out.println("[JVM / tooling] Java 12: Shenandoah (JEP 189), default CDS (JEP 341), G1 (JEP 344/346)");
        out.println("Shenandoah flags: " + String.join(" ", shenandoahFlags()));
        out.println("default CDS archive: $JAVA_HOME/lib/server/classes.jsa (used automatically, -Xshare:off disables it)");
        out.println("G1 idle memory return: " + periodicGcFlag(30_000));
        JavaProcess.Result g1 = version(List.of(periodicGcFlag(30_000)));
        out.println("java " + periodicGcFlag(30_000) + " -version exit code: " + g1.exitCode());
        JavaProcess.Result noCds = version(List.of("-Xshare:off"));
        out.println("java -Xshare:off -version exit code: " + noCds.exitCode());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
