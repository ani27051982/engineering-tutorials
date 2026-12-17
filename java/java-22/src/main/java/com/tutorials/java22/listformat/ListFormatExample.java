package com.tutorials.java22.listformat;

import java.io.PrintStream;
import java.text.ListFormat;
import java.text.ParseException;
import java.util.List;
import java.util.Locale;

/**
 * {@link ListFormat} (new in Java 22): format a list of strings the way a language writes lists,
 * e.g. "a, b, and c" in US English, "a, b und c" in German.
 *
 * <p>Joining with {@code String.join(", ", items)} is wrong for user-facing text: English wants
 * "and" (or "or") before the last item, other languages use different words and punctuation, and
 * two items need no comma at all. {@code ListFormat} uses the Unicode CLDR list patterns:
 * <ul>
 *   <li>{@link ListFormat.Type}: {@code STANDARD} ("and"), {@code OR}, {@code UNIT} (measurements, no conjunction);</li>
 *   <li>{@link ListFormat.Style}: {@code FULL}, {@code SHORT}, {@code NARROW};</li>
 *   <li>{@code parse} goes the other way.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ListFormatExample {

    private ListFormatExample() {
    }

    /**
     * Formats with the given locale, type and style.
     *
     * @param items the items
     * @param locale the language
     * @param type and / or / unit
     * @param style full / short / narrow
     * @return the localized list
     */
    public static String format(List<String> items, Locale locale, ListFormat.Type type, ListFormat.Style style) {
        return ListFormat.getInstance(locale, type, style).format(items);
    }

    /**
     * US English "and" list.
     *
     * @param items the items
     * @return e.g. "red, green, and blue"
     */
    public static String andList(List<String> items) {
        return format(items, Locale.US, ListFormat.Type.STANDARD, ListFormat.Style.FULL);
    }

    /**
     * US English "or" list.
     *
     * @param items the items
     * @return e.g. "tea or coffee"
     */
    public static String orList(List<String> items) {
        return format(items, Locale.US, ListFormat.Type.OR, ListFormat.Style.FULL);
    }

    /**
     * Parses a formatted US English "and" list back into items.
     *
     * @param text e.g. "a, b, and c"
     * @return the items
     * @throws ParseException if the text does not follow the pattern
     */
    public static List<String> parseAndList(String text) throws ParseException {
        return ListFormat.getInstance(Locale.US, ListFormat.Type.STANDARD, ListFormat.Style.FULL).parse(text);
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== java.text.ListFormat (new in Java 22) ==");
        List<String> colors = List.of("red", "green", "blue");
        out.println("String.join -> " + String.join(", ", colors));
        out.println("US STANDARD FULL -> " + andList(colors));
        out.println("US two items -> " + andList(List.of("salt", "pepper")));
        out.println("US one item -> " + andList(List.of("alone")));
        out.println("US OR FULL -> " + orList(List.of("tea", "coffee", "juice")));
        out.println("US UNIT NARROW -> " + format(List.of("3 ft", "7 in"), Locale.US, ListFormat.Type.UNIT, ListFormat.Style.NARROW));
        out.println("German STANDARD -> " + format(colors, Locale.GERMAN, ListFormat.Type.STANDARD, ListFormat.Style.FULL));
        out.println("French STANDARD -> " + format(colors, Locale.FRENCH, ListFormat.Type.STANDARD, ListFormat.Style.FULL));
        try {
            out.println("parse(\"a, b, and c\") -> " + parseAndList("a, b, and c"));
        } catch (ParseException e) {
            throw new IllegalStateException(e);
        }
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
