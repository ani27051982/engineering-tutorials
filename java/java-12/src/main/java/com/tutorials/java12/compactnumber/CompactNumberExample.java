package com.tutorials.java12.compactnumber;

import java.io.PrintStream;
import java.text.NumberFormat;
import java.text.ParseException;
import java.util.Locale;

/**
 * Compact number formatting (Java 12): {@code NumberFormat.getCompactNumberInstance}.
 *
 * <p>Social-media style numbers such as "1K", "2M" or "1 thousand", following the locale's rules
 * from the Unicode CLDR data. The factory takes a {@link Locale} and a style:
 * {@link NumberFormat.Style#SHORT} ("1K") or {@link NumberFormat.Style#LONG} ("1 thousand"). The
 * returned object is a {@code java.text.CompactNumberFormat} and supports {@code parse} too.
 *
 * <p>Points to remember:
 * <ul>
 *   <li>By default no fraction digits are shown and rounding is {@code HALF_EVEN}, so 1,750,000 is
 *       "2M"; call {@code setMaximumFractionDigits(1)} for "1.8M".</li>
 *   <li>Always pass an explicit Locale. With the default locale the output depends on the
 *       machine (and the tests here would not be repeatable).</li>
 *   <li>Like every {@code java.text} format it is <b>not thread-safe</b>: create one per thread or
 *       per use.</li>
 * </ul>
 *
 * <p>Status: Standard (new API in Java 12).
 *
 * @author Animesh Kumar Dubey
 */
public final class CompactNumberExample {

    private CompactNumberExample() {
    }

    /** Formats with the given style in US English. */
    public static String format(long value, NumberFormat.Style style) {
        return NumberFormat.getCompactNumberInstance(Locale.US, style).format(value);
    }

    /** Formats in SHORT style with up to {@code fractionDigits} digits after the point. */
    public static String format(long value, int fractionDigits) {
        NumberFormat compact = NumberFormat.getCompactNumberInstance(Locale.US, NumberFormat.Style.SHORT);
        compact.setMaximumFractionDigits(fractionDigits);
        return compact.format(value);
    }

    /**
     * Parses compact text back into a number: "1K" is 1000.
     *
     * @throws ParseException when the text is not a compact number for US English
     */
    public static Number parse(String text) throws ParseException {
        return NumberFormat.getCompactNumberInstance(Locale.US, NumberFormat.Style.SHORT).parse(text);
    }

    /** Prints the walkthrough; deterministic because the locale is fixed. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 12] NumberFormat.getCompactNumberInstance (Locale.US)");
        long[] values = {999, 1_000, 1_250_000, 1_750_000, 1_000_000_000L, 3_000_000_000_000L};
        for (long value : values) {
            out.println(String.format(Locale.US, "%,d -> SHORT %s, LONG %s", value,
                    format(value, NumberFormat.Style.SHORT), format(value, NumberFormat.Style.LONG)));
        }
        out.println("1,750,000 with 1 fraction digit -> " + format(1_750_000, 1));
        try {
            out.println("parse(\"5K\") = " + parse("5K") + ", parse(\"2M\") = " + parse("2M"));
            parse("lots");
        } catch (ParseException e) {
            out.println("parse(\"lots\") -> ParseException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
