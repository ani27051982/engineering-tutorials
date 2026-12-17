package com.tutorials.java24.jvmfeatures;

import com.tutorials.java24.support.JavaLauncher;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * JVM features of Java 24 that have no Java API, checked by launching a child JVM.
 *
 * <ul>
 *   <li><b>JEP 450, Compact Object Headers</b> (EXPERIMENTAL in 24): 64-bit object headers
 *       shrink from 96-128 bits to 64 bits, saving 10-20% heap for object-heavy programs. Needs
 *       {@code -XX:+UnlockExperimentalVMOptions -XX:+UseCompactObjectHeaders}. (Product feature in
 *       Java 25, JEP 519.)</li>
 *   <li><b>JEP 404, Generational Shenandoah</b> (EXPERIMENTAL in 24):
 *       {@code -XX:+UnlockExperimentalVMOptions -XX:+UseShenandoahGC -XX:ShenandoahGCMode=generational}.
 *       Shenandoah is not in every build (Oracle's builds omit it), so tests skip when it is
 *       missing.</li>
 *   <li><b>JEP 490, ZGC: remove the non-generational mode</b>: {@code -XX:-ZGenerational} is now
 *       ignored with a warning and ZGC always runs generationally.</li>
 *   <li><b>JEP 475, late barrier expansion for G1</b>, <b>JEP 493, linking run-time images without
 *       JMODs</b> (a JDK build option), <b>JEPs 479/501</b> (32-bit ports): no observable switch for
 *       applications; documented in the README only.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class JvmFeaturesExample {

    private JvmFeaturesExample() {
    }

    /**
     * Launches {@code java <options> -XX:+PrintFlagsFinal -version}.
     *
     * @param options JVM options to test
     * @return the child's result
     */
    public static JavaLauncher.Result printFlags(List<String> options) {
        List<String> args = new ArrayList<>(options);
        args.add("-XX:+PrintFlagsFinal");
        args.add("-version");
        return JavaLauncher.run(args.toArray(String[]::new));
    }

    /**
     * Finds a flag's final value in {@code -XX:+PrintFlagsFinal} output (columns: type, name, "=",
     * value, origin).
     *
     * @param printFlagsOutput the child's stdout
     * @param flag flag name
     * @return the value, or empty if absent
     */
    public static Optional<String> flagValue(String printFlagsOutput, String flag) {
        return printFlagsOutput.lines()
                .map(String::strip)
                .map(line -> line.split("\\s+"))
                .filter(cols -> cols.length >= 4 && cols[1].equals(flag) && cols[2].equals("="))
                .map(cols -> cols[3])
                .findFirst();
    }

    /**
     * Final value of {@code UseCompactObjectHeaders} with experimental options unlocked.
     *
     * @param enable whether to pass {@code -XX:+UseCompactObjectHeaders}
     * @return "true", "false" or "absent"
     */
    public static String compactHeaders(boolean enable) {
        List<String> options = new ArrayList<>(List.of("-XX:+UnlockExperimentalVMOptions"));
        if (enable) {
            options.add("-XX:+UseCompactObjectHeaders");
        }
        return flagValue(printFlags(options).stdout(), "UseCompactObjectHeaders").orElse("absent");
    }

    /**
     * Whether this JDK build includes Shenandoah.
     *
     * @return true if {@code -XX:+UseShenandoahGC -version} succeeds
     */
    public static boolean shenandoahAvailable() {
        return JavaLauncher.run("-XX:+UseShenandoahGC", "-version").exitCode() == 0;
    }

    /**
     * Launches ZGC asking for the removed non-generational mode.
     *
     * @return the child's result (exit 0 plus a warning in Java 24)
     */
    public static JavaLauncher.Result zgcNonGenerational() {
        return JavaLauncher.run("-XX:+UseZGC", "-XX:-ZGenerational", "-version");
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== JVM features of Java 24: compact headers (JEP 450), ZGC (JEP 490) ==");
        out.println("UseCompactObjectHeaders default          = " + compactHeaders(false));
        out.println("UseCompactObjectHeaders with the flag    = " + compactHeaders(true) + "  [EXPERIMENTAL in Java 24, JEP 450]");
        JavaLauncher.Result zgc = zgcNonGenerational();
        out.println("-XX:+UseZGC -XX:-ZGenerational -> exit " + zgc.exitCode()
                + ", warning 'Ignoring option ZGenerational': " + zgc.stderr().contains("Ignoring option ZGenerational"));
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
