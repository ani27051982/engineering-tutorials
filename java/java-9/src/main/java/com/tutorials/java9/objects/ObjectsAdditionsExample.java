package com.tutorials.java9.objects;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * {@link Objects} additions in Java 9 (Standard): {@code requireNonNullElse},
 * {@code requireNonNullElseGet}, {@code checkIndex}, {@code checkFromToIndex},
 * {@code checkFromIndexSize}.
 *
 * <ul>
 *   <li>{@code requireNonNullElse(x, default)}: "x, or the default if x is null" without a ternary.
 *       The default itself must not be null.</li>
 *   <li>{@code requireNonNullElseGet(x, supplier)}: same, computing the default lazily.</li>
 *   <li>{@code checkIndex(i, length)} and friends: the JDK's own bounds checks, made public. They
 *       throw {@link IndexOutOfBoundsException} with a clear message, and {@code checkIndex} is a
 *       JIT intrinsic, so custom collections get correct and fast checks.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ObjectsAdditionsExample {

    private ObjectsAdditionsExample() {
    }

    /**
     * Display name with a fallback.
     *
     * @param nickname may be null
     * @return the nickname or "anonymous"
     */
    public static String displayName(String nickname) {
        return Objects.requireNonNullElse(nickname, "anonymous");
    }

    /**
     * Lazily computed fallback: the supplier runs only for null input.
     *
     * @param configured may be null
     * @param calls receives "computed" each time the supplier runs
     * @return the configured value or the computed default
     */
    public static String settingOrDefault(String configured, List<String> calls) {
        return Objects.requireNonNullElseGet(configured, () -> {
            calls.add("computed");
            return "default-setting";
        });
    }

    /** A tiny fixed-capacity buffer that uses the JDK bounds checks. */
    public static final class Buffer {
        private final int[] data;

        /**
         * Creates a buffer.
         *
         * @param values initial contents
         */
        public Buffer(int... values) {
            this.data = values.clone();
        }

        /**
         * Reads one element.
         *
         * @param index the index
         * @return the element
         * @throws IndexOutOfBoundsException if the index is outside [0, size)
         */
        public int get(int index) {
            return data[Objects.checkIndex(index, data.length)]; // returns the index when valid
        }

        /**
         * Sums a half-open range [from, to).
         *
         * @param from start, inclusive
         * @param to end, exclusive
         * @return the sum
         * @throws IndexOutOfBoundsException if the range is invalid
         */
        public int sum(int from, int to) {
            Objects.checkFromToIndex(from, to, data.length);
            int s = 0;
            for (int i = from; i < to; i++) {
                s += data[i];
            }
            return s;
        }

        /**
         * Sums {@code size} elements starting at {@code from}.
         *
         * @param from start
         * @param size how many
         * @return the sum
         * @throws IndexOutOfBoundsException if the slice is invalid
         */
        public int sumSlice(int from, int size) {
            Objects.checkFromIndexSize(from, size, data.length);
            return sum(from, from + size);
        }
    }

    /**
     * Runs a bounds check and reports the exception type it produced. (The exact message wording,
     * e.g. "Index 4 out of bounds for length 4", has changed between JDK releases, so the lesson
     * does not print it; it always names the offending index and the length.)
     *
     * @param action the check to run
     * @return "ok" or the exception's simple class name
     */
    public static String messageOf(Runnable action) {
        try {
            action.run();
            return "ok";
        } catch (IndexOutOfBoundsException e) {
            return e.getClass().getSimpleName();
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Objects additions (Standard in Java 9) ==");
        out.println("displayName(null) = " + displayName(null) + ", displayName(\"neo\") = " + displayName("neo"));
        List<String> calls = new ArrayList<>();
        out.println("settingOrDefault(\"x\") = " + settingOrDefault("x", calls) + ", supplier calls " + calls.size());
        out.println("settingOrDefault(null) = " + settingOrDefault(null, calls) + ", supplier calls " + calls.size());
        Buffer b = new Buffer(1, 2, 3, 4);
        out.println("get(2) = " + b.get(2) + ", sum(1,3) = " + b.sum(1, 3) + ", sumSlice(2,2) = " + b.sumSlice(2, 2));
        out.println("get(4): " + messageOf(() -> b.get(4)));
        out.println("sum(3,1): " + messageOf(() -> b.sum(3, 1)));
        out.println("sumSlice(3,5): " + messageOf(() -> b.sumSlice(3, 5)));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
