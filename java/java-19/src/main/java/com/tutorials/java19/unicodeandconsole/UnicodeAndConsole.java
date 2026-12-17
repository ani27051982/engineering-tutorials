package com.tutorials.java19.unicodeandconsole;

import java.io.PrintStream;

/**
 * Java 19 (Standard): Unicode 14.0 support and the {@code stdout.encoding} /
 * {@code stderr.encoding} system properties.
 *
 * <p><b>Unicode 14.0</b>: {@link Character} and {@link String} know 838 new characters,
 * including five new scripts ({@link Character.UnicodeScript#VITHKUQI}, {@code TOTO},
 * {@code TANGSA}, {@code CYPRO_MINOAN}, {@code OLD_UYGHUR}) and new blocks such as
 * {@code ARABIC_EXTENDED_B} and {@code LATIN_EXTENDED_F}. Regex classes like
 * {@code \p{IsVithkuqi}} work from Java 19 on. Code that asks the JDK about characters (is it
 * a letter? which script?) gets new answers after an upgrade.
 *
 * <p><b>stdout.encoding</b>: Java 18 made UTF-8 the default for files, but {@code System.out}
 * and {@code System.err} still have to match the terminal. Java 19 exposes the charset they
 * use as {@code stdout.encoding} / {@code stderr.encoding} (the console's charset when attached
 * to a terminal, otherwise {@code native.encoding}). Setting them on the command line, e.g.
 * {@code -Dstdout.encoding=UTF-8}, changes how {@code System.out} encodes.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnicodeAndConsole {

    /** U+10570 VITHKUQI CAPITAL LETTER A, added in Unicode 14 (Java 19). */
    public static final int VITHKUQI_CAPITAL_A = 0x10570;

    /** U+1E290 TOTO LETTER PA, added in Unicode 14 (Java 19). */
    public static final int TOTO_LETTER_PA = 0x1E290;

    private UnicodeAndConsole() {
    }

    /** Script of a code point, e.g. VITHKUQI for U+10570. */
    public static Character.UnicodeScript scriptOf(int codePoint) {
        return Character.UnicodeScript.of(codePoint);
    }

    /** Block of a code point, or null if it is in no block. */
    public static Character.UnicodeBlock blockOf(int codePoint) {
        return Character.UnicodeBlock.of(codePoint);
    }

    /** Lower-case form of a code point (case mappings are part of the Unicode data). */
    public static int toLowerCase(int codePoint) {
        return Character.toLowerCase(codePoint);
    }

    /** True if the string matches {@code \p{IsVithkuqi}+}, a regex script class new in 19. */
    public static boolean isAllVithkuqi(String text) {
        return text.matches("\\p{IsVithkuqi}+");
    }

    /** The charset System.out uses, as reported by the Java 19 property (null before 19). */
    public static String stdoutEncoding() {
        return System.getProperty("stdout.encoding");
    }

    /** Prints the walkthrough (only facts about the Unicode data, never the machine's console charset). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 19] Unicode 14.0 + stdout.encoding / stderr.encoding");
        out.println("U+10570 script = " + scriptOf(VITHKUQI_CAPITAL_A) + ", block = " + blockOf(VITHKUQI_CAPITAL_A)
                + ", letter = " + Character.isLetter(VITHKUQI_CAPITAL_A));
        out.println("U+10570 lower case = U+" + Integer.toHexString(toLowerCase(VITHKUQI_CAPITAL_A)).toUpperCase(java.util.Locale.ROOT));
        out.println("U+1E290 script = " + scriptOf(TOTO_LETTER_PA) + ", block = " + blockOf(TOTO_LETTER_PA));
        out.println("\\p{IsVithkuqi}+ matches U+10570 = " + isAllVithkuqi(new String(Character.toChars(VITHKUQI_CAPITAL_A))));
        out.println("stdout.encoding is set = " + (stdoutEncoding() != null)
                + ", stderr.encoding is set = " + (System.getProperty("stderr.encoding") != null));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
