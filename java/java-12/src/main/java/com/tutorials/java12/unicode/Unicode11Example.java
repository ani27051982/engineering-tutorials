package com.tutorials.java12.unicode;

import java.io.PrintStream;

/**
 * Unicode 11 support (Java 12): the JDK's character data moves from Unicode 10 to Unicode 11.
 *
 * <p>Unicode 11 added 684 characters, among them the Georgian Mtavruli capital letters
 * (U+1C90..U+1CBF) and new emoji such as U+1F970 SMILING FACE WITH SMILING EYES AND THREE HEARTS
 * and the hair components like U+1F9B0 EMOJI COMPONENT RED HAIR. On Java 11 these code points are
 * undefined; on Java 12 {@code Character} knows their names and categories.
 *
 * <p>Status: Standard (JDK 12 character data update, no JEP).
 *
 * @author Animesh Kumar Dubey
 */
public final class Unicode11Example {

    /** U+1F970, new in Unicode 11. */
    public static final int SMILING_FACE_WITH_HEARTS = 0x1F970;

    /** U+1F9B0, new in Unicode 11. */
    public static final int RED_HAIR = 0x1F9B0;

    /** U+1C90, the first Georgian Mtavruli capital letter, new in Unicode 11. */
    public static final int GEORGIAN_MTAVRULI_AN = 0x1C90;

    private Unicode11Example() {
    }

    /** One line: code point, defined?, name. */
    public static String describe(int codePoint) {
        return String.format("U+%04X defined=%b name=%s", codePoint, Character.isDefined(codePoint), Character.getName(codePoint));
    }

    /** Prints the walkthrough; deterministic for Java 12 and later. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 12] Unicode 11 character data");
        out.println(describe(SMILING_FACE_WITH_HEARTS));
        out.println(describe(RED_HAIR));
        out.println(describe(GEORGIAN_MTAVRULI_AN) + " upperCase=" + Character.isUpperCase(GEORGIAN_MTAVRULI_AN));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
