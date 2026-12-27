package com.tutorials.java14.patternmatching;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Pattern matching for {@code instanceof}, FIRST PREVIEW (JEP 305, Java 14). Compile and run with
 * {@code --enable-preview} on JDK 14 exactly.
 *
 * <p>The old idiom repeats the type three times: test it, declare a variable, cast:
 * <pre>
 * if (obj instanceof String) {
 *     String s = (String) obj;
 *     ...
 * }
 * </pre>
 * JEP 305 adds a <i>type test pattern</i>: {@code obj instanceof String s} tests the type and, when
 * the test succeeds, binds {@code s} to {@code obj} already cast. The binding variable is in scope
 * only where the compiler can prove the test succeeded ("flow scoping"):
 * <ul>
 *   <li>in the true branch of the {@code if};</li>
 *   <li>on the right of {@code &&} ({@code obj instanceof String s && !s.isEmpty()});</li>
 *   <li>NOT on the right of a plain test and {@code ||}, where the test has failed (compile error);
 *       after a negated test, {@code !(o instanceof String s) || s.isEmpty()}, it is in scope;</li>
 *   <li>after {@code if (!(obj instanceof String s)) return ...;}, because the rest of the method
 *       only runs when the test succeeded.</li>
 * </ul>
 * In Java 14 (and 15) binding variables are implicitly {@code final}; Java 16 (JEP 394), which
 * made the feature standard, lifted that restriction. A null {@code obj} never matches.
 *
 * <p>Status: Preview (JEP 305, 1st preview in Java 14; 2nd preview in 15 (JEP 375); standard in
 * 16 (JEP 394)).
 *
 * @author Animesh Kumar Dubey
 */
public final class InstanceofPatternExample {

    private InstanceofPatternExample() {
    }

    /** One pattern per branch: each branch gets a variable of exactly the tested type. */
    public static String describe(Object value) {
        if (value instanceof Integer i) {
            return "int " + (i + 1) + " (value + 1)";
        } else if (value instanceof String s) {
            return "text of length " + s.length();
        } else if (value instanceof int[] array) {
            return "int[] with " + array.length + " elements";
        } else if (value instanceof List<?> list) {
            return "list of " + list.size();
        }
        return "something else: " + value; // also reached for null: null never matches a pattern
    }

    /** The binding is usable on the right of {@code &&}, which only runs when the test matched. */
    public static boolean isNonBlankText(Object value) {
        return value instanceof String s && !s.isBlank();
    }

    /**
     * Early exit with a negated test: after the {@code if}, {@code number} is in scope because the
     * method returned whenever the test failed.
     */
    public static int doubled(Object value) {
        if (!(value instanceof Integer number)) {
            return -1;
        }
        return number * 2;
    }

    /**
     * A money class whose {@code equals} uses a pattern: the classic place where test-and-cast
     * boilerplate appears.
     *
     * @author Animesh Kumar Dubey
     */
    public static final class Money {
        private final long cents;
        private final String currency;

        /** Creates an amount. */
        public Money(long cents, String currency) {
            this.cents = cents;
            this.currency = currency;
        }

        /** Equal when the other object is Money with the same amount and currency. */
        @Override
        public boolean equals(Object other) {
            return other instanceof Money m && m.cents == cents && m.currency.equals(currency);
        }

        @Override
        public int hashCode() {
            return Long.hashCode(cents) * 31 + currency.hashCode();
        }
    }

    /** Sums only the numbers in a mixed list, using a pattern per element. */
    public static long sumOfNumbers(List<?> values) {
        long sum = 0;
        for (Object value : values) {
            if (value instanceof Number n) {
                sum += n.longValue();
            }
        }
        return sum;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 14, JEP 305] pattern matching for instanceof (1st preview)");
        List<Object> samples = new ArrayList<>();
        samples.add(41);
        samples.add("records");
        samples.add(new int[] {1, 2, 3});
        samples.add(List.of("a", "b"));
        samples.add(2.5);
        samples.add(null);
        for (Object sample : samples) {
            out.println("describe -> " + describe(sample));
        }
        out.println("isNonBlankText(\"  \") = " + isNonBlankText("  ") + ", isNonBlankText(\"x\") = " + isNonBlankText("x"));
        out.println("doubled(21) = " + doubled(21) + ", doubled(\"21\") = " + doubled("21"));
        out.println("Money equals via pattern: " + new Money(100, "EUR").equals(new Money(100, "EUR"))
                + ", vs String: " + new Money(100, "EUR").equals("100 EUR"));
        out.println("sumOfNumbers([1, \"x\", 2.9, 3L]) = " + sumOfNumbers(List.of(1, "x", 2.9, 3L)));
    }

    /** Runs the demo on the console: {@code java --enable-preview -cp target/classes ...}. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
