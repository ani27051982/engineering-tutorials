package com.tutorials.java10.versioning;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Time-based release versioning (JEP 322, Standard in Java 10).
 *
 * <p>From Java 10 on, a feature release ships every six months (March and September) and the
 * version number is {@code $FEATURE.$INTERIM.$UPDATE.$PATCH}: {@code 10.0.2} is the second
 * update of feature release 10. {@link Runtime.Version} got matching accessors:
 * {@code feature()}, {@code interim()}, {@code update()}, {@code patch()}. Java 9's
 * {@code major()}, {@code minor()} and {@code security()} still work but are deprecated, because
 * the "minor" and "security" names no longer describe what the numbers mean.
 *
 * <p>Two new system properties come with it: {@code java.version.date} (the GA date of the
 * release, ISO format) and {@code java.vendor.version} (an optional vendor string; may be
 * absent). The launcher prints both in {@code java --version}.
 *
 * <p>Common mistake: parsing {@code java.version} by hand (it was {@code "1.8.0_181"}, then
 * {@code "9.0.4"}, now {@code "10.0.2"}); use {@link Runtime#version()} instead.
 *
 * @author Animesh Kumar Dubey
 */
public final class TimeBasedVersionExample {

    private TimeBasedVersionExample() {
    }

    /**
     * Splits a version string with the Java 10 accessors.
     *
     * @param text e.g. "10.0.2+13"
     * @return a description with feature/interim/update/patch and the build number
     */
    public static String describe(String text) {
        Runtime.Version v = Runtime.Version.parse(text);
        return text + " -> feature=" + v.feature() + " interim=" + v.interim() + " update=" + v.update()
                + " patch=" + v.patch() + " build=" + v.build().map(String::valueOf).orElse("-");
    }

    /**
     * Shows that the deprecated Java 9 accessors return the same numbers under old names.
     *
     * @param text a version string
     * @return the old and the new names side by side
     */
    @SuppressWarnings("deprecation") // major/minor/security are deprecated since 10, on purpose here
    public static String oldNamesSameNumbers(String text) {
        Runtime.Version v = Runtime.Version.parse(text);
        return "major=" + v.major() + "/feature=" + v.feature() + ", minor=" + v.minor() + "/interim=" + v.interim()
                + ", security=" + v.security() + "/update=" + v.update();
    }

    /**
     * Picks the releases that are at least a given feature version, the way an application
     * should gate on the Java version (compare numbers, never strings).
     *
     * @param versions version strings
     * @param minimumFeature smallest acceptable feature release
     * @return the versions that qualify, in input order
     */
    public static List<String> atLeast(List<String> versions, int minimumFeature) {
        var result = new ArrayList<String>();
        for (var text : versions) {
            if (Runtime.Version.parse(text).feature() >= minimumFeature) {
                result.add(text);
            }
        }
        return result;
    }

    /**
     * Checks the java.version.date property's format without printing the (build-dependent) date.
     *
     * @return whether the property exists and looks like yyyy-mm-dd
     */
    public static boolean versionDateLooksLikeIsoDate() {
        String date = System.getProperty("java.version.date");
        return date != null && date.matches("\\d{4}-\\d{2}-\\d{2}");
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Time-based release versioning (JEP 322, Standard in Java 10) ==");
        out.println(describe("10"));
        out.println(describe("10.0.2+13"));
        out.println(describe("11.0.21.1+9"));
        out.println(oldNamesSameNumbers("10.0.2"));
        out.println("feature >= 10 among [9.0.4, 10, 10.0.1, 11]: " + atLeast(List.of("9.0.4", "10", "10.0.1", "11"), 10));
        out.println("java.version.date is an ISO date: " + versionDateLooksLikeIsoDate());
        out.println("running on feature release 10 or later: " + (Runtime.version().feature() >= 10));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
