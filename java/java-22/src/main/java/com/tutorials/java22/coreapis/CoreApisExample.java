package com.tutorials.java22.coreapis;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

/**
 * Smaller core-library additions and changes in Java 22.
 *
 * <ul>
 *   <li>{@link Class#forPrimitiveName(String)}: "int" to {@code int.class}; {@code Class.forName("int")}
 *       has always failed, so frameworks kept their own lookup tables;</li>
 *   <li>{@link StandardCharsets#UTF_32}, {@code UTF_32BE}, {@code UTF_32LE}: constants instead of
 *       {@code Charset.forName("UTF-32")} (which can throw);</li>
 *   <li>{@link RandomGenerator#equiDoubles(double, double, boolean, boolean)}: uniformly spaced
 *       doubles in a range, with explicit control of whether each bound is included. The classic
 *       {@code nextDouble(a, b)} can be slightly biased for wide ranges because of rounding;</li>
 *   <li>Unicode 15.1: new characters and the block {@code CJK_UNIFIED_IDEOGRAPHS_EXTENSION_I};</li>
 *   <li>behaviour change: Gregorian era names now come from CLDR, so {@link Locale#ROOT} formats
 *       "BCE"/"CE" where it used to print "BC"/"AD".</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class CoreApisExample {

    private CoreApisExample() {
    }

    /**
     * Resolves a primitive type by name.
     *
     * @param name e.g. "int", "void"
     * @return the class, or null when the name is not a primitive type
     */
    public static Class<?> primitive(String name) {
        // Returns null (does not throw) for unknown names such as "Integer" or "string".
        return Class.forPrimitiveName(name);
    }

    /**
     * Encodes text as UTF-32 big endian.
     *
     * @param text any text
     * @return number of bytes (always 4 per code point)
     */
    public static int utf32Bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_32BE).length;
    }

    /**
     * Draws {@code count} equidistributed doubles in [left, right) from a seeded generator and
     * checks they are all inside the half-open range.
     *
     * @param seed generator seed
     * @param left inclusive lower bound
     * @param right exclusive upper bound
     * @param count how many to draw
     * @return true when every value respects the bounds
     */
    public static boolean equiDoublesStayInRange(long seed, double left, double right, int count) {
        RandomGenerator generator = new SplittableRandom(seed);
        return generator.equiDoubles(left, right, true, false) // include left, exclude right
                .limit(count)
                .allMatch(d -> d >= left && d < right);
    }

    /**
     * Formats the era of a date in the root locale.
     *
     * @param date any date
     * @return "CE" or "BCE" (since Java 22; "AD"/"BC" before)
     */
    public static String rootEra(LocalDate date) {
        return DateTimeFormatter.ofPattern("G", Locale.ROOT).format(date);
    }

    /**
     * Prints the walkthrough (the random values themselves are not printed).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Core API additions (Java 22) ==");
        out.println("Class.forPrimitiveName(\"int\") = " + primitive("int"));
        out.println("Class.forPrimitiveName(\"void\") = " + primitive("void"));
        out.println("Class.forPrimitiveName(\"Integer\") = " + primitive("Integer"));
        out.println("UTF_32BE bytes of \"A\\uD83D\\uDE00\" (2 code points) = " + utf32Bytes("A\uD83D\uDE00"));
        out.println("equiDoubles(0, 1, true, false) 1000 values in range: " + equiDoublesStayInRange(42, 0, 1, 1000));
        out.println("Unicode 15.1 block of U+2EBF0 = " + Character.UnicodeBlock.of(0x2EBF0));
        out.println("ROOT era of 2024-01-01 = " + rootEra(LocalDate.of(2024, 1, 1))
                + ", of year -5 = " + rootEra(LocalDate.of(-5, 1, 1)));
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
