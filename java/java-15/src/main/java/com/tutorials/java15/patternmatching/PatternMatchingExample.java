package com.tutorials.java15.patternmatching;

import java.io.PrintStream;
import java.util.List;

/**
 * Pattern matching for {@code instanceof} (JEP 375, PREVIEW in Java 15, second preview).
 *
 * <p>The old idiom tests a type and then casts:
 * <pre>{@code
 * if (obj instanceof String) {
 *     String s = (String) obj;   // repeated type, easy to get wrong when refactoring
 *     ...
 * }
 * }</pre>
 * With a <em>type pattern</em> the test declares a binding variable that is only in scope where
 * the test is known to be true: {@code if (obj instanceof String s) { s.length(); }}.
 * The scope follows the flow of the code ("flow scoping"). To the right of
 * {@code obj instanceof String s &&} the binding exists, to the right of
 * {@code obj instanceof String s ||} it does not. A negated test turns this round: the binding
 * exists to the right of {@code !(obj instanceof String s) ||} (see {@link #initial(Object)}), and
 * after {@code if (!(obj instanceof String s)) return;} it exists for the rest of the method.
 *
 * <p><b>PREVIEW in Java 15</b> (same design as the first preview in 14): compile and run with
 * {@code --enable-preview} on JDK 15 exactly. In Java 15 binding variables are implicitly final;
 * Java 16 (JEP 394, standard) lifted that restriction, so this lesson never assigns to them.
 *
 * @author Animesh Kumar Dubey
 */
public final class PatternMatchingExample {

    private PatternMatchingExample() {
    }

    /**
     * Classifies a value with type patterns and guards written with {@code &&}.
     *
     * @param value anything, including null
     * @return a description
     */
    public static String describe(Object value) {
        // null instanceof X is always false, so null falls through to the end without an NPE.
        if (value instanceof Integer i && i > 100) {
            // i is in scope here because the && only runs the right side when the test matched
            return "large integer " + i;
        }
        if (value instanceof Integer i) {
            // a new, unrelated binding called i: the previous one is out of scope
            return "integer " + i;
        }
        if (value instanceof String s && !s.isEmpty()) {
            return "string of length " + s.length();
        }
        if (value instanceof List<?> list) {
            // a generic type can be matched with a wildcard (List<String> does not compile here)
            return "list with " + list.size() + " element(s)";
        }
        return "something else: " + value;
    }

    /**
     * Flow scoping with a negated test: the binding is in scope after the early return.
     *
     * @param value anything
     * @return the upper-cased first character, or "?" when the value is not a non-empty String
     */
    public static String initial(Object value) {
        if (!(value instanceof String s) || s.isEmpty()) {
            // here s is NOT in scope: we only know that the test failed or the string is empty
            return "?";
        }
        // here s IS in scope: the compiler knows the method returned otherwise
        return s.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * A value class whose {@code equals} is the textbook use of the pattern.
     */
    public static final class Temperature {
        private final int degrees;
        private final String unit;

        /**
         * Creates a temperature.
         *
         * @param degrees the value
         * @param unit    "C" or "F"
         */
        public Temperature(int degrees, String unit) {
            this.degrees = degrees;
            this.unit = unit;
        }

        @Override
        public boolean equals(Object o) {
            // One expression instead of instanceof + cast + field comparisons on separate lines.
            return o instanceof Temperature t && t.degrees == degrees && t.unit.equals(unit);
        }

        @Override
        public int hashCode() {
            return 31 * degrees + unit.hashCode();
        }

        @Override
        public String toString() {
            return degrees + unit;
        }
    }

    /**
     * Sums the numeric values in a mixed list; strings are parsed, anything else is skipped.
     *
     * @param values a mixed list
     * @return the total
     */
    public static long total(List<?> values) {
        long sum = 0;
        for (Object v : values) {
            if (v instanceof Number n) {
                sum += n.longValue();
            } else if (v instanceof String s && s.chars().allMatch(Character::isDigit) && !s.isEmpty()) {
                sum += Long.parseLong(s);
            }
        }
        return sum;
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Pattern matching for instanceof [PREVIEW in Java 15, JEP 375, second preview] ==");
        for (Object value : new Object[]{7, 1000, "hello", "", List.of(1, 2), null, 2.5}) {
            // show strings in quotes so the empty string is visible
            String shown = value instanceof String text ? "\"" + text + "\"" : String.valueOf(value);
            out.println("describe(" + shown + ") = " + describe(value));
        }
        out.println("initial(\"java\") = " + initial("java"));
        out.println("initial(42)     = " + initial(42));
        out.println("new Temperature(20, \"C\").equals(new Temperature(20, \"C\")) = "
                + new Temperature(20, "C").equals(new Temperature(20, "C")));
        out.println("new Temperature(20, \"C\").equals(\"20C\")                   = "
                + new Temperature(20, "C").equals("20C"));
        out.println("total([1, \"2\", 3L, \"x\", 4.9]) = " + total(List.of(1, "2", 3L, "x", 4.9)));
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
