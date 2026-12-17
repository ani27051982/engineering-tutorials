package com.tutorials.java9.versionstring;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

/**
 * New version-string scheme (JEP 223, Standard in Java 9) and {@link Runtime.Version}.
 *
 * <p>Java 8 versions looked like {@code 1.8.0_151-b12}: a leading "1.", an "update" number after
 * an underscore, and every tool parsed {@code java.version} differently. Java 9 switched to
 * {@code $MAJOR.$MINOR.$SECURITY(-$PRE)?(+$BUILD)?(-$OPT)?}, e.g. {@code 9.0.4+11}, and added a
 * parser: {@code Runtime.version()} for the running JVM and {@code Runtime.Version.parse(text)}.
 * Versions are {@link Comparable}, so feature checks become {@code Runtime.version().major() >= 9}
 * instead of string tricks. (Java 10 renamed the components feature/interim/update/patch; see
 * the java-10 lesson.)
 *
 * <p>The demo parses fixed strings, so its output does not depend on which JDK runs it.
 *
 * @author Animesh Kumar Dubey
 */
public final class RuntimeVersionExample {

    private RuntimeVersionExample() {
    }

    /**
     * Describes a parsed version.
     *
     * @param text a version string
     * @return its components
     */
    @SuppressWarnings("deprecation") // major/minor/security are the Java 9 names (deprecated in 10)
    public static String describe(String text) {
        Runtime.Version v = Runtime.Version.parse(text);
        return text + " -> major=" + v.major() + " minor=" + v.minor() + " security=" + v.security()
                + " pre=" + v.pre().orElse("-") + " build=" + v.build().map(String::valueOf).orElse("-")
                + " optional=" + v.optional().orElse("-") + " version=" + v.version();
    }

    /**
     * Sorts version strings by their real order (string order would put 9.0.10 before 9.0.2).
     *
     * @param texts version strings
     * @return the strings sorted as versions
     */
    public static List<String> sortVersions(List<String> texts) {
        List<Runtime.Version> versions = new ArrayList<>();
        for (String t : texts) {
            versions.add(Runtime.Version.parse(t));
        }
        versions.sort(null); // natural order: Runtime.Version implements Comparable
        List<String> out = new ArrayList<>();
        for (Runtime.Version v : versions) {
            out.add(v.toString());
        }
        return out;
    }

    /**
     * The check a library would make before using a Java 9 API.
     *
     * @return true when running on Java 9 or later (always, for this module)
     */
    @SuppressWarnings("deprecation")
    public static boolean atLeastJava9() {
        return Runtime.version().major() >= 9;
    }

    /**
     * Old-style strings are rejected by the new parser.
     *
     * @return the exception type for "1.8.0_151"
     */
    public static String parseOldStyle() {
        try {
            Runtime.Version.parse("1.8.0_151");
            return "accepted?";
        } catch (IllegalArgumentException e) {
            return "IllegalArgumentException";
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== New version-string scheme (JEP 223, Standard in Java 9) ==");
        out.println(describe("9"));
        out.println(describe("9.0.4+11"));
        out.println(describe("9-ea+19"));
        out.println(describe("9.0.1+11-LTS"));
        out.println("sorted: " + sortVersions(List.of("9.0.10", "9.0.2", "9", "9-ea", "9.0.1+11")));
        out.println("old style 1.8.0_151: " + parseOldStyle());
        out.println("running on Java 9 or later: " + atLeastJava9());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
