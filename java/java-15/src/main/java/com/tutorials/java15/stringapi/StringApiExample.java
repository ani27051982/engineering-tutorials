package com.tutorials.java15.stringapi;

import java.io.PrintStream;
import java.nio.CharBuffer;

/**
 * String methods that became standard in Java 15 together with text blocks, plus
 * {@link CharSequence#isEmpty()} (new default method in Java 15).
 *
 * <ul>
 *   <li>{@link String#formatted(Object...)}: {@code "x=%d".formatted(1)}, the instance form of
 *       {@link String#format(String, Object...)}; reads naturally after a text block.</li>
 *   <li>{@link String#stripIndent()}: applies the text-block indentation algorithm to any string
 *       at run time (useful when the text comes from a file, not from source code).</li>
 *   <li>{@link String#translateEscapes()}: turns the two characters {@code \} {@code n} into a real
 *       newline and so on, exactly like the compiler does for literals.</li>
 *   <li>{@link CharSequence#isEmpty()}: {@code length() == 0} for every CharSequence
 *       (StringBuilder, CharBuffer, ...), not only for String.</li>
 * </ul>
 * The three String methods appeared in Java 13 as preview APIs (deprecated for removal while in
 * preview) and became permanent, ordinary methods in Java 15.
 *
 * @author Animesh Kumar Dubey
 */
public final class StringApiExample {

    private StringApiExample() {
    }

    /**
     * Formats an order line with {@link String#formatted(Object...)}.
     *
     * @param item     item name
     * @param quantity how many
     * @return e.g. {@code "book     x  3"}
     */
    public static String orderLine(String item, int quantity) {
        // Same format syntax as String.format; the template is the receiver instead of arg 0.
        // Like String.format it uses the default locale, and even %d follows it: with the locale
        // ar-EG it prints Arabic-Indic digits. formatted() takes no Locale, so this line uses %3s,
        // which prints the plain Integer.toString digits everywhere. When a number needs %d or
        // %,.2f, use String.format(locale, template, ...).
        return "%-8s x%3s".formatted(item, quantity);
    }

    /**
     * Removes incidental indentation at run time.
     *
     * @param text text with a common indentation, for example read from a config file
     * @return the text with the common indentation removed and trailing spaces stripped
     */
    public static String unindent(String text) {
        // stripIndent uses the same rules as the compiler uses for text blocks: the minimum
        // indentation of the non-blank lines (and of a blank LAST line) is removed from every
        // line, trailing whitespace is removed, and line terminators become \n.
        return text.stripIndent();
    }

    /**
     * Interprets escape sequences that arrived as plain characters (for example from user input).
     *
     * @param raw text that contains backslash escapes such as {@code \t} or {@code \101}
     * @return the text with the escapes translated
     * @throws IllegalArgumentException for an unknown escape such as {@code \q}
     */
    public static String unescape(String raw) {
        // Supports \b \t \n \f \r \s \" \' \\ , octal escapes (\0 - \377) and \<line-end>.
        // Unicode escapes (backslash u) are NOT translated: the compiler handles those much earlier,
        // so they are not escape sequences in the language sense.
        return raw.translateEscapes();
    }

    /**
     * Uses the new {@link CharSequence#isEmpty()} default method on any char sequence.
     *
     * @param text any CharSequence
     * @return true when it has no characters
     */
    public static boolean isEmptyInput(CharSequence text) {
        // Before Java 15 this needed text.length() == 0 because isEmpty() existed only on String.
        return text.isEmpty();
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== String API made standard in Java 15 ==");
        out.println("orderLine(\"book\", 3)   = [" + orderLine("book", 3) + "]");
        out.println("orderLine(\"pencil\", 12) = [" + orderLine("pencil", 12) + "]");

        // No line break after the last line: the minimum indentation (4) is removed.
        String indented = "    first\n      second\n    third   ";
        out.println("unindent(\"    first\\n      second\\n    third   \") =");
        for (String line : unindent(indented).split("\n")) {
            out.println("  [" + line + "]");
        }
        // With a final line break the LAST line is empty, has indentation 0 and counts (it plays
        // the role of a text block's closing delimiter), so nothing is removed, only trailing spaces.
        out.println("same text + \"\\n\" at the end =");
        for (String line : unindent(indented + "\n").split("\n")) {
            out.println("  [" + line + "]");
        }

        out.println("unescape(\"tab\\\\there\") contains a real tab: "
                + unescape("tab\\there").contains("\t"));
        out.println("unescape(\"\\\\101\\\\102\") = " + unescape("\\101\\102") + " (octal escapes)");
        out.println("unescape(\"line\\\\nbreak\") has " + unescape("line\\nbreak").lines().count() + " lines");
        try {
            unescape("bad \\q escape");
        } catch (IllegalArgumentException e) {
            // The message text is an implementation detail; the exception type is the contract.
            out.println("unescape(\"bad \\\\q escape\") -> " + e.getClass().getSimpleName());
        }

        out.println("isEmptyInput(new StringBuilder())       = " + isEmptyInput(new StringBuilder()));
        out.println("isEmptyInput(new StringBuilder(\"x\"))    = " + isEmptyInput(new StringBuilder("x")));
        out.println("isEmptyInput(CharBuffer.allocate(0))    = " + isEmptyInput(CharBuffer.allocate(0)));
        // A CharBuffer's "length" is what remains between position and limit, so a full buffer
        // whose position reached the limit is empty too.
        CharBuffer buffer = CharBuffer.wrap("abc");
        buffer.position(3);
        out.println("isEmptyInput(CharBuffer at its limit)   = " + isEmptyInput(buffer));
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
