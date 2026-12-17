package com.tutorials.java25.jvmfeatures;

import com.tutorials.java25.support.JavaLauncher;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * JVM features of Java 25 that have no Java API, checked by launching a child JVM with the switch.
 *
 * <ul>
 *   <li><b>JEP 519, Compact Object Headers</b> (product feature in 25, experimental in 24 as
 *       JEP 450): object headers shrink from 12-16 bytes to 8 bytes on 64-bit, which cuts heap use
 *       of small-object-heavy applications by roughly 10-20%. Still off by default; enable with
 *       {@code -XX:+UseCompactObjectHeaders} (no {@code UnlockExperimentalVMOptions} any more).</li>
 *   <li><b>JEP 521, Generational Shenandoah</b> (product in 25, experimental in 24): select with
 *       {@code -XX:+UseShenandoahGC -XX:ShenandoahGCMode=generational}. Shenandoah is not part of
 *       every JDK build (Oracle's builds omit it), so tests skip when it is missing.</li>
 *   <li><b>JEP 503, Remove the 32-bit x86 port</b>: Java 25 builds exist only for 64-bit x86
 *       (and other 64-bit/ARM ports). Nothing to run; documented in the README.</li>
 * </ul>
 * The child JVMs only run {@code -version} with {@code -XX:+PrintFlagsFinal}, then this class
 * reads the flag's final value from the printed table.
 *
 * @author Animesh Kumar Dubey
 */
public final class JvmFeaturesExample {

    private JvmFeaturesExample() {
    }

    /**
     * Launches {@code java <options> -XX:+PrintFlagsFinal -version} and returns the result.
     *
     * @param options JVM options to test
     * @return exit code and output of the child JVM
     */
    public static JavaLauncher.Result printFlags(List<String> options) {
        List<String> args = new ArrayList<>(options);
        args.add("-XX:+PrintFlagsFinal");
        args.add("-version");
        return JavaLauncher.run(args.toArray(String[]::new));
    }

    /**
     * Finds a flag's value in {@code -XX:+PrintFlagsFinal} output. Lines look like
     * {@code "     bool UseCompactObjectHeaders   = true   {product lp64_product} {command line}"}.
     *
     * @param printFlagsOutput the child's stdout
     * @param flag flag name, e.g. "UseCompactObjectHeaders"
     * @return the value as text, or empty if the flag is not in the table
     */
    public static Optional<String> flagValue(String printFlagsOutput, String flag) {
        return printFlagsOutput.lines()
                .map(String::strip)
                .map(line -> line.split("\\s+"))
                // columns: type, name, "=", value, ...
                .filter(cols -> cols.length >= 4 && cols[1].equals(flag) && cols[2].equals("="))
                .map(cols -> cols[3])
                .findFirst();
    }

    /**
     * The final value of {@code UseCompactObjectHeaders} with the given options.
     *
     * @param options JVM options, e.g. {@code ["-XX:+UseCompactObjectHeaders"]}
     * @return "true"/"false", or "absent" if the JVM does not know the flag
     */
    public static String compactHeaders(List<String> options) {
        return flagValue(printFlags(options).stdout(), "UseCompactObjectHeaders").orElse("absent");
    }

    /**
     * Whether this JDK build includes the Shenandoah collector at all.
     *
     * @return true if {@code -XX:+UseShenandoahGC -version} succeeds
     */
    public static boolean shenandoahAvailable() {
        return JavaLauncher.run("-XX:+UseShenandoahGC", "-version").exitCode() == 0;
    }

    /**
     * The Shenandoah mode the JVM settles on for the given options.
     *
     * @param options e.g. {@code ["-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational"]}
     * @return the value of {@code ShenandoahGCMode}, or "absent"
     */
    public static String shenandoahMode(List<String> options) {
        return flagValue(printFlags(options).stdout(), "ShenandoahGCMode").orElse("absent");
    }

    /**
     * Prints the walkthrough (compact headers only, since that flag exists in every build).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== JVM features: compact object headers (JEP 519, product in Java 25) ==");
        out.println("default:                        UseCompactObjectHeaders = " + compactHeaders(List.of()));
        out.println("-XX:+UseCompactObjectHeaders:   UseCompactObjectHeaders = " + compactHeaders(List.of("-XX:+UseCompactObjectHeaders")));
        out.println("(no -XX:+UnlockExperimentalVMOptions needed since Java 25)");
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
