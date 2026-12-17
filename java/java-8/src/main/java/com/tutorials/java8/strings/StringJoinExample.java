package com.tutorials.java8.strings;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/**
 * {@code String.join} and {@link StringJoiner} (JEP 109, Standard in Java 8).
 *
 * <p><strong>Problem solved:</strong> joining with a separator used to need a loop with a
 * "first element?" flag or a trailing-comma trim. Java 8 adds three ways that all share the
 * same engine:
 * <ul>
 *   <li>{@code String.join(", ", elements)}: the quick one-liner.</li>
 *   <li>{@code new StringJoiner(", ", "[", "]")}: incremental, with prefix, suffix and an
 *       {@code emptyValue} for the no-elements case.</li>
 *   <li>{@code Collectors.joining(...)}: the stream version (uses StringJoiner internally).</li>
 * </ul>
 * Null elements are joined as the text {@code "null"}; a null delimiter or a null array/iterable
 * throws {@link NullPointerException}.
 *
 * @author Animesh Kumar Dubey
 */
public final class StringJoinExample {

    private StringJoinExample() {
    }

    /**
     * String.join with varargs.
     *
     * @param delimiter the separator
     * @param parts the parts
     * @return the joined text
     */
    public static String joinVarargs(String delimiter, String... parts) {
        return String.join(delimiter, parts);
    }

    /**
     * String.join with any Iterable of CharSequence.
     *
     * @param parts the parts
     * @return a path-like string, e.g. "usr/local/bin"
     */
    public static String joinPath(List<String> parts) {
        return String.join("/", parts);
    }

    /**
     * StringJoiner with prefix/suffix and a custom value for "nothing added".
     *
     * @param items the items (may be empty)
     * @return a bracketed list, or "EMPTY" when there are no items
     */
    public static String bracketed(List<String> items) {
        StringJoiner joiner = new StringJoiner(", ", "[", "]");
        // Without setEmptyValue an empty joiner prints prefix+suffix: "[]".
        joiner.setEmptyValue("EMPTY");
        for (String item : items) {
            joiner.add(item);
        }
        return joiner.toString();
    }

    /**
     * StringJoiner.merge appends another joiner's content (without its prefix/suffix) as one element.
     *
     * @return the merged result
     */
    public static String merged() {
        StringJoiner fruits = new StringJoiner(", ", "{", "}");
        fruits.add("apple").add("pear");
        StringJoiner veg = new StringJoiner("+", "<", ">");
        veg.add("kale").add("leek");
        // veg's own delimiter "+" is kept inside; its prefix and suffix are dropped.
        return fruits.merge(veg).toString();
    }

    /**
     * The stream equivalent, joining only the non-blank values.
     *
     * @param values the values
     * @return a CSV line of the non-blank values
     */
    public static String csvOfNonBlank(List<String> values) {
        return values.stream().filter(v -> v != null && !v.trim().isEmpty()).collect(Collectors.joining(","));
    }

    /**
     * Null elements become the text "null".
     *
     * @return the result of joining a list that contains null
     */
    public static String joinWithNullElement() {
        return String.join("-", Arrays.asList("a", null, "c"));
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== String.join / StringJoiner (JEP 109, Standard in Java 8) ==");
        out.println("String.join(\", \", varargs) = " + joinVarargs(", ", "red", "green", "blue"));
        out.println("String.join(\"/\", list) = " + joinPath(Arrays.asList("usr", "local", "bin")));
        out.println("StringJoiner = " + bracketed(Arrays.asList("x", "y")) + ", empty = "
                + bracketed(Arrays.<String>asList()));
        out.println("StringJoiner.merge = " + merged());
        out.println("Collectors.joining non-blank = " + csvOfNonBlank(Arrays.asList("a", " ", "b", null, "c")));
        out.println("null element = " + joinWithNullElement());
        out.println("length of joiner = " + new StringJoiner(",").add("ab").add("cd").length());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
