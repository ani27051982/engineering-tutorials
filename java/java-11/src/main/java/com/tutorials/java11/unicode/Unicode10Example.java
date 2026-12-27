package com.tutorials.java11.unicode;

import java.io.PrintStream;
import java.util.Locale;

/**
 * Unicode 10 support (JEP 327, Java 11): {@code Character}, {@code String}, regular expressions
 * and {@code java.text} know the 16,018 characters added in Unicode 9 and 10.
 *
 * <p>Java 10 understood Unicode 8. Java 11 jumps to Unicode 10, which added, for example,
 * U+20BF BITCOIN SIGN and emoji such as U+1F9D0 FACE WITH MONOCLE. On an older JDK
 * {@code Character.isDefined(0x20BF)} is false and {@code Character.getName} returns null;
 * on Java 11 they are known letters of the standard. Each later JDK keeps raising the version
 * (Java 12: Unicode 11, Java 13: Unicode 12.1, ...).
 *
 * <p>Status: Standard (JEP 327).
 *
 * @author Animesh Kumar Dubey
 */
public final class Unicode10Example {

    /** U+20BF BITCOIN SIGN, new in Unicode 10. */
    public static final int BITCOIN_SIGN = 0x20BF;

    /** U+1F9D0 FACE WITH MONOCLE, new in Unicode 10 (outside the 16-bit range: a surrogate pair). */
    public static final int FACE_WITH_MONOCLE = 0x1F9D0;

    private Unicode10Example() {
    }

    /** One line about a code point: defined?, official name, category, UTF-16 length. */
    public static String describe(int codePoint) {
        return String.format(Locale.ROOT, "U+%04X defined=%b name=%s type=%d utf16Length=%d",
                codePoint,
                Character.isDefined(codePoint),
                Character.getName(codePoint), // the name from the Unicode database, or null
                Character.getType(codePoint), // a Character.* category constant
                Character.charCount(codePoint));
    }

    /** True for the currency-symbol category, which the bitcoin sign belongs to. */
    public static boolean isCurrencySymbol(int codePoint) {
        return Character.getType(codePoint) == Character.CURRENCY_SYMBOL;
    }

    /** Prints the walkthrough; deterministic for a given JDK version. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11, JEP 327] Unicode 10");
        out.println(describe(BITCOIN_SIGN));
        out.println("  is a currency symbol (\\p{Sc}): " + isCurrencySymbol(BITCOIN_SIGN)
                + ", regex agrees: " + Character.toString(BITCOIN_SIGN).matches("\\p{Sc}"));
        out.println(describe(FACE_WITH_MONOCLE));
        out.println("  block: " + Character.UnicodeBlock.of(FACE_WITH_MONOCLE));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
