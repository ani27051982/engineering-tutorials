package com.tutorials.java11.stringapi;

import java.io.PrintStream;
import java.util.List;
import java.util.stream.Collectors;

/**
 * New {@link String} methods in Java 11: {@code isBlank}, {@code lines}, {@code strip},
 * {@code stripLeading}, {@code stripTrailing}, {@code repeat}, plus {@code Character.toString(int)}.
 *
 * <p>Key idea: the old {@code trim()} only removes characters {@code <= ' '} (ASCII control
 * characters and the space). The new {@code strip*} methods and {@code isBlank} use
 * {@link Character#isWhitespace(int)}, which also knows Unicode spaces such as U+2003 EM SPACE
 * or U+3000 IDEOGRAPHIC SPACE (but not the non-breaking U+00A0, which all of them keep). For text
 * that may come from anywhere, prefer {@code strip()}.
 *
 * <p>Status: Standard (new API in Java 11).
 *
 * @author Animesh Kumar Dubey
 */
public final class StringApiExample {

    /** U+2003 EM SPACE: whitespace by Unicode rules, but {@code trim()} does not remove it. */
    public static final String EM_SPACE = "\u2003";

    private StringApiExample() {
    }

    /** {@code isBlank()}: true for empty or whitespace-only text ({@code isEmpty()} only checks length 0). */
    public static boolean isBlank(String s) {
        return s.isBlank();
    }

    /**
     * {@code lines()}: a lazy {@code Stream<String>} split on \n, \r or \r\n; terminators are
     * removed and a trailing empty line is not produced.
     */
    public static List<String> lines(String text) {
        return text.lines().collect(Collectors.toList());
    }

    /** {@code strip()}: removes leading and trailing Unicode whitespace. */
    public static String strip(String s) {
        return s.strip();
    }

    /** {@code trim()} for comparison: only removes code points up to U+0020. */
    public static String trim(String s) {
        return s.trim();
    }

    /** {@code stripLeading()}: removes whitespace at the start only. */
    public static String stripLeading(String s) {
        return s.stripLeading();
    }

    /** {@code stripTrailing()}: removes whitespace at the end only. */
    public static String stripTrailing(String s) {
        return s.stripTrailing();
    }

    /**
     * {@code repeat(n)}: the string concatenated n times; {@code repeat(0)} is "" and a negative
     * count throws IllegalArgumentException.
     */
    public static String repeat(String s, int count) {
        return s.repeat(count);
    }

    /** Draws a box around a title, a typical use of {@code repeat}. */
    public static String box(String title) {
        String border = "+" + "-".repeat(title.length() + 2) + "+";
        return border + "\n| " + title + " |\n" + border;
    }

    /** {@code Character.toString(int codePoint)} (Java 11): works beyond the 16-bit char range. */
    public static String fromCodePoint(int codePoint) {
        return Character.toString(codePoint);
    }

    /** Shows a string with its invisible characters made visible, for the demo output. */
    static String show(String s) {
        return "[" + s.replace(EM_SPACE, "<EM>").replace("\t", "<TAB>").replace("\n", "<LF>") + "]";
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11] new String methods");
        out.println("\"\".isBlank() = " + isBlank("") + ", \" \\t\\n\".isBlank() = " + isBlank(" \t\n")
                + ", \" a \".isBlank() = " + isBlank(" a "));
        out.println("\"a\\nb\\r\\nc\\n\".lines() = " + lines("a\nb\r\nc\n"));
        String padded = EM_SPACE + " hello\t" + EM_SPACE;
        out.println("text                = " + show(padded));
        out.println("text.trim()         = " + show(trim(padded)) + "  (EM SPACE survives)");
        out.println("text.strip()        = " + show(strip(padded)));
        out.println("text.stripLeading() = " + show(stripLeading(padded)));
        out.println("text.stripTrailing()= " + show(stripTrailing(padded)));
        out.println("\"ab\".repeat(3) = " + repeat("ab", 3) + ", \"ab\".repeat(0) = \"" + repeat("ab", 0) + "\"");
        out.println(box("Java 11"));
        out.println("Character.toString(0x1F600).length() = " + fromCodePoint(0x1F600).length()
                + " (one emoji = two UTF-16 chars)");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
