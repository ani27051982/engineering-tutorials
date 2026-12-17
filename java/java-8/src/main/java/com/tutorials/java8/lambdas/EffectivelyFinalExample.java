package com.tutorials.java8.lambdas;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Effectively final variables (part of JEP 126, Standard in Java 8): lambdas and anonymous
 * classes may capture a local variable without the {@code final} keyword, as long as the
 * variable is never reassigned.
 *
 * <p>Java 7 forced you to write {@code final} on every local used by an anonymous class.
 * Java 8 relaxed that: the compiler checks that the variable is <em>effectively</em> final (it
 * would still compile if you added {@code final}). The rule exists because the lambda receives a
 * <strong>copy</strong> of the value; if the local could change afterwards, the copy and the
 * variable would silently disagree, and with threads that would be a data race.
 *
 * <p>What does <em>not</em> compile (shown in comments, because it cannot be in a compiling file):
 * <pre>
 *   int count = 0;
 *   Runnable r = () -&gt; count++;   // error: local variables referenced from a lambda
 *                                 //        expression must be final or effectively final
 * </pre>
 * The usual fixes are shown below: compute a new final value, use a mutable holder such as
 * {@link AtomicInteger}, or (best) restructure the loop as a stream.
 *
 * @author Animesh Kumar Dubey
 */
public final class EffectivelyFinalExample {

    private EffectivelyFinalExample() {
    }

    /**
     * Captures a local that is never reassigned; no {@code final} keyword needed.
     *
     * @param base the base greeting
     * @return a supplier that appends "!" to the captured greeting
     */
    public static Supplier<String> captureEffectivelyFinal(String base) {
        String greeting = base + ", world"; // assigned once -> effectively final
        // greeting = "x";  // uncommenting this line makes the lambda below a compile error
        return () -> greeting + "!";
    }

    /**
     * Counts matching words with a lambda by mutating an {@link AtomicInteger} the lambda captured.
     * The reference {@code counter} is effectively final; the object it points to is mutable.
     *
     * @param words the words to scan
     * @param minLength the minimum length that counts as a match
     * @return how many words are at least {@code minLength} long
     */
    public static int countLongWordsWithHolder(List<String> words, int minLength) {
        AtomicInteger counter = new AtomicInteger();
        // Allowed: we never reassign counter, we only call a method on it.
        words.forEach(w -> {
            if (w.length() >= minLength) {
                counter.incrementAndGet();
            }
        });
        return counter.get();
    }

    /**
     * Same count without any mutable state: the idiomatic Java 8 way.
     *
     * @param words the words to scan
     * @param minLength the minimum length that counts as a match
     * @return how many words are at least {@code minLength} long
     */
    public static long countLongWordsWithStream(List<String> words, int minLength) {
        // minLength is a parameter that is never reassigned, so it is effectively final too.
        return words.stream().filter(w -> w.length() >= minLength).count();
    }

    /**
     * Shows that each lambda captures the value at the time it was created, by creating one per
     * loop iteration from a fresh (effectively final) copy of the loop counter.
     *
     * @param n how many suppliers to create
     * @return the values the suppliers return, in creation order
     */
    public static List<Integer> capturePerIteration(int n) {
        List<IntSupplier> suppliers = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            // "i" changes every iteration, so it cannot be captured directly.
            // A fresh local per iteration is effectively final and can be.
            int snapshot = i;
            suppliers.add(() -> snapshot * 10);
        }
        List<Integer> values = new ArrayList<>();
        for (IntSupplier s : suppliers) {
            values.add(s.getAsInt());
        }
        return values;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Effectively final captures (Java 8) ==");
        out.println("captured greeting: " + captureEffectivelyFinal("Hello").get());
        List<String> words = Arrays.asList("lambda", "is", "a", "compact", "function");
        out.println("long words via AtomicInteger holder: " + countLongWordsWithHolder(words, 5));
        out.println("long words via stream (no mutation): " + countLongWordsWithStream(words, 5));
        out.println("one capture per loop iteration: " + capturePerIteration(4));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
