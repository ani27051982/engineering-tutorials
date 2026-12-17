package com.tutorials.java14.removals;

import java.io.PrintStream;
import java.lang.module.ModuleFinder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * What Java 14 removed, checked at run time instead of just claimed.
 *
 * <ul>
 *   <li><b>JEP 367, Pack200 removed</b>: the {@code java.util.jar.Pack200} API, the
 *       {@code jdk.pack} module and the {@code pack200}/{@code unpack200} tools are gone
 *       (deprecated in Java 11, JEP 336). Plain jar/zip compression or jlink replaces them.</li>
 *   <li><b>JEP 363, CMS removed</b>: the Concurrent Mark Sweep collector is gone. The flag
 *       {@code -XX:+UseConcMarkSweepGC} is now "obsolete": the JVM prints a warning, ignores it and
 *       starts with the default collector (G1), so old start scripts keep working but no longer get
 *       CMS. The integration test starts such a JVM and reads the warning.</li>
 * </ul>
 * Deprecated (still present) in 14: the ParallelScavenge + SerialOld GC combination (JEP 366)
 * and the Solaris and SPARC ports (JEP 362); see the README.
 *
 * <p>Status: Removals (JEP 363, JEP 367).
 *
 * @author Animesh Kumar Dubey
 */
public final class RemovalsExample {

    /** The obsolete flag that used to select CMS. */
    public static final String CMS_FLAG = "-XX:+UseConcMarkSweepGC";

    private RemovalsExample() {
    }

    /** True when {@code java.util.jar.Pack200} can no longer be loaded. */
    public static boolean pack200ApiRemoved() {
        try {
            Class.forName("java.util.jar.Pack200");
            return false;
        } catch (ClassNotFoundException e) {
            return true;
        }
    }

    /** True when the JDK image still contains the named module (searched in the system image). */
    public static boolean systemModulePresent(String name) {
        return ModuleFinder.ofSystem().find(name).isPresent();
    }

    /** True when {@code $JAVA_HOME/bin/<tool>} exists (with or without a .exe suffix). */
    public static boolean toolPresent(String tool) {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        return Files.exists(bin.resolve(tool)) || Files.exists(bin.resolve(tool + ".exe"));
    }

    /** Launcher arguments that ask for CMS; the JVM ignores the flag with a warning since 14. */
    public static List<String> cmsLaunchArgs() {
        return List.of(CMS_FLAG, "-version");
    }

    /**
     * The warning a Java 14 JVM prints for the CMS flag (it names the release that removed it).
     * Obsolete flags expire a few releases later: JDK 17 refuses to start with this flag.
     */
    public static String expectedCmsWarning() {
        return "Ignoring option UseConcMarkSweepGC; support was removed in 14.0";
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[REMOVED in Java 14] Pack200 (JEP 367) and the CMS collector (JEP 363)");
        out.println("java.util.jar.Pack200 removed: " + pack200ApiRemoved());
        out.println("module jdk.pack present: " + systemModulePresent("jdk.pack"));
        out.println("tool bin/pack200 present: " + toolPresent("pack200") + ", bin/unpack200 present: " + toolPresent("unpack200"));
        out.println("java " + String.join(" ", cmsLaunchArgs()) + " -> warning: " + expectedCmsWarning());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
