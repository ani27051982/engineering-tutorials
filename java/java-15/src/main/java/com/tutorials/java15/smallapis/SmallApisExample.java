package com.tutorials.java15.smallapis;

import java.io.PrintStream;
import java.lang.invoke.MethodHandles;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.TreeMap;

/**
 * Smaller API additions in Java 15 (all STANDARD), found by comparing the Java 14 and Java 15 API.
 *
 * <ul>
 *   <li>{@link Math#absExact(int)} / {@link Math#absExact(long)} (and the {@code StrictMath}
 *       twins): like {@code abs}, but throw instead of silently returning a negative number for
 *       {@code MIN_VALUE}.</li>
 *   <li>{@link TreeMap} now overrides {@code putIfAbsent}, {@code computeIfAbsent},
 *       {@code computeIfPresent}, {@code compute} and {@code merge}: same results as the
 *       {@code Map} defaults, but one tree walk instead of two.</li>
 *   <li>{@link NoSuchElementException} gained constructors that take a cause.</li>
 *   <li>{@link DecimalFormatSymbols#getMonetaryGroupingSeparator()}: some locales group currency
 *       amounts differently from plain numbers.</li>
 *   <li>Unicode 13.0 support: new blocks/scripts such as
 *       {@code Character.UnicodeBlock.SYMBOLS_FOR_LEGACY_COMPUTING}.</li>
 *   <li>{@link MethodHandles.Lookup#ensureInitialized(Class)}: run a class's static initializer
 *       on purpose (replacement for the old {@code Unsafe.ensureClassInitialized}).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SmallApisExample {

    private SmallApisExample() {
    }

    /**
     * Absolute value that refuses to overflow.
     *
     * @param value any int
     * @return |value|
     * @throws ArithmeticException for {@code Integer.MIN_VALUE}, whose absolute value is not an int
     */
    public static int safeAbs(int value) {
        // Math.abs(Integer.MIN_VALUE) == Integer.MIN_VALUE (still negative!) because
        // +2147483648 does not fit in an int. absExact turns that silent bug into an exception.
        return Math.absExact(value);
    }

    /**
     * Counts words with {@link TreeMap#merge}, now a native TreeMap operation.
     *
     * @param words some words
     * @return word counts in alphabetical order
     */
    public static TreeMap<String, Integer> countWords(List<String> words) {
        TreeMap<String, Integer> counts = new TreeMap<>();
        for (String word : words) {
            // merge: insert 1, or combine the old value with 1. Since Java 15 TreeMap does this
            // in a single descent of the red-black tree.
            counts.merge(word, 1, Integer::sum);
        }
        return counts;
    }

    /**
     * An iterator over a fixed list that reports exhaustion with a chained cause, using the
     * {@code NoSuchElementException(String, Throwable)} constructor added in Java 15.
     *
     * @param items the items
     * @return an iterator that wraps the underlying index error as the cause
     */
    public static Iterator<String> strictIterator(List<String> items) {
        List<String> copy = new ArrayList<>(items);
        return new Iterator<>() {
            private int index;

            @Override
            public boolean hasNext() {
                return index < copy.size();
            }

            @Override
            public String next() {
                try {
                    return copy.get(index++);
                } catch (IndexOutOfBoundsException e) {
                    // Keep the low-level error as the cause instead of losing it.
                    throw new NoSuchElementException("no element at position " + (index - 1), e);
                }
            }
        };
    }

    /**
     * The grouping separator a locale uses for currency amounts.
     *
     * @param locale the locale
     * @return the monetary grouping separator character
     */
    public static char monetaryGrouping(Locale locale) {
        return DecimalFormatSymbols.getInstance(locale).getMonetaryGroupingSeparator();
    }

    /**
     * Looks up the Unicode block of a code point.
     *
     * @param codePoint a code point
     * @return the block name, or "none"
     */
    public static String blockOf(int codePoint) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(codePoint);
        return block == null ? "none" : block.toString();
    }

    /** A class with a visible static initializer, used by {@link #initializeOnPurpose()}. */
    static final class LazyConfig {
        /** Set to true when the static initializer runs. */
        static boolean loaded;

        static {
            loaded = true;
        }

        private LazyConfig() {
        }
    }

    /**
     * Initializes {@link LazyConfig} explicitly with {@code Lookup.ensureInitialized}.
     *
     * @return the value of {@code LazyConfig.loaded} after the call
     */
    public static boolean initializeOnPurpose() {
        try {
            // The class must be accessible to the lookup: a public class of an exported package, or
            // (as here) a class of the same package. Otherwise IllegalAccessException.
            MethodHandles.lookup().ensureInitialized(LazyConfig.class);
            return LazyConfig.loaded;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Smaller Java 15 APIs ==");
        out.println("Math.abs(Integer.MIN_VALUE)  = " + Math.abs(Integer.MIN_VALUE) + "  (silent overflow)");
        out.println("safeAbs(-42)                 = " + safeAbs(-42));
        try {
            safeAbs(Integer.MIN_VALUE);
        } catch (ArithmeticException e) {
            out.println("safeAbs(Integer.MIN_VALUE)   -> ArithmeticException: " + e.getMessage());
        }
        out.println("countWords                   = " + countWords(List.of("b", "a", "b", "c", "b")));
        Iterator<String> it = strictIterator(List.of("only"));
        out.println("strictIterator.next()        = " + it.next());
        try {
            it.next();
        } catch (NoSuchElementException e) {
            out.println("strictIterator.next() again  -> " + e.getMessage()
                    + ", cause = " + e.getCause().getClass().getSimpleName());
        }
        out.println("monetary grouping en-US      = '" + monetaryGrouping(Locale.US) + "'");
        out.println("monetary grouping de-DE      = '" + monetaryGrouping(Locale.GERMANY) + "'");
        out.println("block of U+1FB00             = " + blockOf(0x1FB00) + "  (Unicode 13, new in Java 15)");
        out.println("ensureInitialized -> loaded  = " + initializeOnPurpose());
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
