package com.tutorials.java16.patternmatching;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pattern matching for {@code instanceof} (JEP 394, STANDARD in Java 16).
 *
 * <p>{@code obj instanceof String s} tests the type, casts and binds {@code s} in one step. The
 * binding is in scope only where the match is certain ("flow scoping"): inside the {@code if}, on
 * the right of {@code &&}, or after an early exit on the negated test.
 *
 * <p>What changed when it became standard in 16 (compared with the 14/15 previews):
 * <ul>
 *   <li>pattern variables are no longer implicitly {@code final}: they can be reassigned like
 *       any local variable (declare them {@code final} explicitly if you want);</li>
 *   <li>it is a compile-time error when the expression's static type is already a subtype of the
 *       pattern type ({@code String s = ...; s instanceof CharSequence cs}), because such a test
 *       is always true (except null) and almost certainly a mistake.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class PatternMatchingExample {

    private PatternMatchingExample() {
    }

    /**
     * Converts a loosely typed configuration value to an int.
     *
     * @param value an Integer, a numeric String, a Boolean or anything else
     * @return the int value
     * @throws IllegalArgumentException for unsupported values (including null)
     */
    public static int toInt(Object value) {
        if (value instanceof Integer i) {
            return i;
        } else if (value instanceof String s && !s.isBlank()) {
            return Integer.parseInt(s.strip());
        } else if (value instanceof Boolean b) {
            return b ? 1 : 0;
        }
        throw new IllegalArgumentException("cannot convert " + value);
    }

    /**
     * Reassigns a pattern variable, legal since Java 16.
     *
     * @param value anything
     * @return the value's text, trimmed and upper-cased when it was a String
     */
    public static String normalise(Object value) {
        if (value instanceof String s) {
            s = s.strip();                       // compile error in Java 14/15, fine since 16
            s = s.toUpperCase(Locale.ROOT);
            return s;
        }
        return String.valueOf(value);
    }

    /**
     * Flow scoping: the binding survives an early {@code continue}.
     *
     * @param values mixed values
     * @return lengths of the non-empty strings only
     */
    public static List<Integer> lengths(List<?> values) {
        List<Integer> result = new ArrayList<>();
        for (Object v : values) {
            if (!(v instanceof String s) || s.isEmpty()) {
                continue;
            }
            result.add(s.length()); // s is in scope: we only get here when the match succeeded
        }
        return result;
    }

    /**
     * Walks a JSON-like tree made of Maps, Lists, Strings and Numbers and counts leaves.
     *
     * @param node a node of the tree
     * @return number of leaf values
     */
    public static int countLeaves(Object node) {
        if (node instanceof Map<?, ?> map) {
            int sum = 0;
            for (Object child : map.values()) {
                sum += countLeaves(child);
            }
            return sum;
        }
        if (node instanceof List<?> list) {
            return list.stream().mapToInt(PatternMatchingExample::countLeaves).sum();
        }
        return node == null ? 0 : 1;
    }

    /** Immutable money value whose equals is the textbook use of the pattern. */
    public static final class Money {
        private final long cents;
        private final String currency;

        /**
         * Creates an amount.
         *
         * @param cents    amount in cents
         * @param currency currency code
         */
        public Money(long cents, String currency) {
            this.cents = cents;
            this.currency = currency;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || o instanceof Money m && m.cents == cents && m.currency.equals(currency);
        }

        @Override
        public int hashCode() {
            return Long.hashCode(cents) * 31 + currency.hashCode();
        }
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Pattern matching for instanceof (JEP 394, standard in Java 16) ==");
        out.println("toInt(7)        = " + toInt(7));
        out.println("toInt(\" 12 \")   = " + toInt(" 12 "));
        out.println("toInt(true)     = " + toInt(true));
        try {
            toInt(2.5);
        } catch (IllegalArgumentException e) {
            out.println("toInt(2.5)      -> " + e.getMessage());
        }
        out.println("normalise(\"  java \") = " + normalise("  java "));
        out.println("normalise(16)        = " + normalise(16));
        out.println("lengths([\"ab\", \"\", 3, \"xyz\"]) = " + lengths(List.of("ab", "", 3, "xyz")));
        Object tree = Map.of("name", "demo", "tags", List.of("a", "b"), "meta", Map.of("v", 16));
        out.println("countLeaves(tree)   = " + countLeaves(tree));
        out.println("Money equals        = " + new Money(100, "EUR").equals(new Money(100, "EUR")));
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
