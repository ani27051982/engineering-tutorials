package com.tutorials.java20.unicode15;

import java.io.PrintStream;
import java.util.regex.Pattern;

/**
 * Java 20 (Standard): the JDK supports Unicode 15.0.
 *
 * <p>Each Java release updates {@link Character}, {@link String} case mapping, {@link
 * java.text.BreakIterator} and the regex engine to a newer Unicode version. Unicode 15.0 adds
 * 4,489 characters, among them two new scripts, Kawi ({@link Character.UnicodeScript#KAWI}) and
 * Nag Mundari ({@link Character.UnicodeScript#NAG_MUNDARI}), the CJK Extension H block and
 * new emoji. For an application this means new answers from {@code Character.isLetter},
 * {@code Character.getType}, {@code UnicodeScript.of} and regex classes such as
 * {@code \p{IsKawi}} once it runs on Java 20; code that hard-codes Unicode tables does not.
 *
 * @author Animesh Kumar Dubey
 */
public final class Unicode15 {

    /** KAWI LETTER A (U+11F04). */
    public static final int KAWI_LETTER_A = 0x11F04;

    /** NAG MUNDARI LETTER O (U+1E4D0). */
    public static final int NAG_MUNDARI_LETTER_O = 0x1E4D0;

    /** First code point of CJK Unified Ideographs Extension H (U+31350). */
    public static final int CJK_EXT_H_FIRST = 0x31350;

    private Unicode15() {
    }

    /** The script of a code point, as the running JDK's Unicode tables see it. */
    public static Character.UnicodeScript scriptOf(int codePoint) {
        return Character.UnicodeScript.of(codePoint);
    }

    /** The block of a code point (null if unassigned to any block). */
    public static Character.UnicodeBlock blockOf(int codePoint) {
        return Character.UnicodeBlock.of(codePoint);
    }

    /** Whether text consists only of Kawi characters, using the regex script class. */
    public static boolean isAllKawi(String text) {
        return Pattern.matches("\\p{IsKawi}+", text);
    }

    /** "U+XXXX" form of a code point. */
    public static String name(int codePoint) {
        return "U+" + Integer.toHexString(codePoint).toUpperCase(java.util.Locale.ROOT);
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 20] Unicode 15.0 support");
        for (int cp : new int[] {KAWI_LETTER_A, NAG_MUNDARI_LETTER_O, CJK_EXT_H_FIRST}) {
            out.println(name(cp) + " script=" + scriptOf(cp) + " block=" + blockOf(cp)
                    + " letter=" + Character.isLetter(cp) + " defined=" + Character.isDefined(cp));
        }
        String kawi = new String(Character.toChars(KAWI_LETTER_A)) + new String(Character.toChars(KAWI_LETTER_A + 1));
        out.println("\\p{IsKawi}+ matches two Kawi letters = " + isAllKawi(kawi));
        out.println("\\p{IsKawi}+ matches \"abc\" = " + isAllKawi("abc"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
