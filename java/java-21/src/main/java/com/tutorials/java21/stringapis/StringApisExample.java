package com.tutorials.java21.stringapis;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * New String and StringBuilder methods in Java 21: bounded {@code indexOf}, {@code splitWithDelimiters}
 * and {@code StringBuilder.repeat}.
 *
 * <ul>
 *   <li>{@link String#indexOf(int, int, int)} and {@link String#indexOf(String, int, int)} search only
 *       inside {@code [beginIndex, endIndex)}. Unlike the old {@code indexOf(ch, fromIndex)}, which
 *       silently clamps a bad index, the new overloads <em>throw</em>
 *       {@link StringIndexOutOfBoundsException} for an illegal range, so bugs surface early. They also
 *       avoid creating a {@code substring} just to search part of a string.</li>
 *   <li>{@link String#splitWithDelimiters(String, int)} (and {@link Pattern#splitWithDelimiters}) works
 *       like {@code split} but keeps the matched delimiters in the result, alternating
 *       text, delimiter, text... Handy for tokenizers that must not lose the separators.</li>
 *   <li>{@link StringBuilder#repeat(CharSequence, int)} and {@link StringBuilder#repeat(int, int)}
 *       append something {@code n} times without a loop or a temporary {@code String.repeat}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class StringApisExample {

    private StringApisExample() {
    }

    /**
     * Finds {@code ch} only inside the first {@code limit} characters of {@code text}.
     *
     * @param text the text to search
     * @param ch the character to find
     * @param limit exclusive end of the search window
     * @return the index, or -1 if not inside the window
     * @throws StringIndexOutOfBoundsException if {@code limit} is negative or past the end
     */
    public static int indexOfWithin(String text, char ch, int limit) {
        // New in 21: the search range is [0, limit). No substring is created.
        return text.indexOf(ch, 0, limit);
    }

    /**
     * Tokenizes a simple arithmetic expression, keeping the operators as tokens.
     *
     * @param expression e.g. "12+3*4"
     * @return tokens e.g. [12, +, 3, *, 4]
     */
    public static String[] tokenize(String expression) {
        // limit 0 = split as often as possible (same meaning as String.split).
        return expression.splitWithDelimiters("[+\\-*/]", 0);
    }

    /**
     * Same as {@link #tokenize} but through a reusable compiled {@link Pattern}.
     *
     * @param csv a line with ',' or ';' separators
     * @return the parts with their separators
     */
    public static String[] splitKeepingSeparators(String csv) {
        return Pattern.compile("[,;]").splitWithDelimiters(csv, 0);
    }

    /**
     * Draws a box border such as "+-----+" with {@link StringBuilder#repeat}.
     *
     * @param width inner width
     * @return the border line
     * @throws IllegalArgumentException if width is negative (repeat rejects negative counts)
     */
    public static String border(int width) {
        return new StringBuilder()
                .append('+')
                .repeat('-', width)         // repeat(int codePoint, int count)
                .append('+')
                .toString();
    }

    /**
     * Repeats a whole char sequence.
     *
     * @param unit the text to repeat
     * @param times how many times
     * @return the result
     */
    public static String repeatSequence(CharSequence unit, int times) {
        return new StringBuilder().repeat(unit, times).toString(); // repeat(CharSequence, int)
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== New String / StringBuilder methods (Java 21) ==");
        out.println("indexOfWithin(\"hello world\", 'o', 5) = " + indexOfWithin("hello world", 'o', 5));
        out.println("indexOfWithin(\"hello world\", 'w', 5) = " + indexOfWithin("hello world", 'w', 5));
        out.println("\"hello\".indexOf(\"lo\", 0, 5) = " + "hello".indexOf("lo", 0, 5));
        try {
            indexOfWithin("abc", 'a', 10);
        } catch (StringIndexOutOfBoundsException e) {
            out.println("indexOf with end past the string -> StringIndexOutOfBoundsException");
        }
        out.println("tokenize(\"12+3*4-5\") = " + Arrays.toString(tokenize("12+3*4-5")));
        out.println("old split loses them: " + Arrays.toString("12+3*4-5".split("[+\\-*/]")));
        out.println("splitKeepingSeparators(\"a,b;;c\") = " + Arrays.toString(splitKeepingSeparators("a,b;;c")));
        out.println("\"a,b;;c\".splitWithDelimiters(\"[,;]\", 2) = "
                + Arrays.toString("a,b;;c".splitWithDelimiters("[,;]", 2)));
        out.println("border(5) = " + border(5));
        out.println("repeatSequence(\"ab\", 3) = " + repeatSequence("ab", 3));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
