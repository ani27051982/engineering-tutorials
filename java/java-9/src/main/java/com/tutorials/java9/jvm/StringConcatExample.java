package com.tutorials.java9.jvm;

import java.io.PrintStream;

/**
 * Indify String Concatenation (JEP 280) and Compact Strings (JEP 254): two JVM-level changes of
 * Java 9 with no new API, explained and checked for real.
 *
 * <p><strong>JEP 280:</strong> javac used to compile {@code "a" + x + "b"} into a
 * {@code StringBuilder} chain baked into your class file. From Java 9 (with {@code --release 9} or
 * later) it emits one {@code invokedynamic} to {@code StringConcatFactory.makeConcatWithConstants};
 * the JVM picks the concatenation strategy at run time, so later JDKs make old class files faster
 * without recompiling. {@code JvmToolingIntegrationTest} runs {@code javap -c} on this class and
 * checks for that call site.
 *
 * <p><strong>JEP 254:</strong> a {@code String} used to store UTF-16 {@code char[]} (2 bytes per
 * character). Java 9 stores Latin-1-only strings as one byte per character plus a coder flag,
 * roughly halving the heap used by typical strings. It is invisible to code; it can be switched off
 * with {@code -XX:-CompactStrings}. The integration test does that and compares two things: this
 * demo prints the same lines either way, and the array behind {@code "hello"} grows from 5 to 10
 * bytes.
 *
 * @author Animesh Kumar Dubey
 */
public final class StringConcatExample {

    private StringConcatExample() {
    }

    /**
     * A plain concatenation; compiled with --release 9 it becomes a single invokedynamic.
     *
     * @param name a name
     * @param count a number
     * @return the concatenated label
     */
    public static String label(String name, int count) {
        return "item " + name + " x" + count + "!";
    }

    /**
     * Code that behaves identically with and without compact strings: mixed Latin-1 and non-Latin-1.
     *
     * @return lengths and a round trip that must not depend on the internal representation
     */
    public static String compactStringsAreInvisible() {
        String latin = "plain ascii";
        String mixed = latin + " \u20ac"; // the euro sign forces the UTF-16 representation internally
        return "latin length=" + latin.length() + ", mixed length=" + mixed.length()
                + ", mixed ends with euro: " + (mixed.charAt(mixed.length() - 1) == '\u20ac');
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Indify string concat (JEP 280) and compact strings (JEP 254), JVM changes in Java 9 ==");
        out.println("label(\"pen\", 3) = " + label("pen", 3));
        out.println(compactStringsAreInvisible());
    }

    /** Runs the demo on the console (the integration test also runs it with -XX:-CompactStrings). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
