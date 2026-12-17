package com.tutorials.java8.streams;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Parallel streams (JEP 107, Standard in Java 8), used with care.
 *
 * <p>{@code collection.parallelStream()} or {@code stream.parallel()} splits the source into
 * chunks and processes them on the common {@code ForkJoinPool}. It is a one-word change, which
 * is exactly why it is easy to misuse. A parallel pipeline gives the same answer as the
 * sequential one <em>only if</em>:
 * <ul>
 *   <li>the operations are stateless and do not touch shared mutable state,</li>
 *   <li>{@code reduce} uses an associative function and a true identity value,</li>
 *   <li>you use {@code collect} (which gives each thread its own container) instead of adding to
 *       a shared list from {@code forEach}.</li>
 * </ul>
 * Order: {@code forEach} on a parallel stream runs in any order; {@code forEachOrdered} and
 * {@code collect(toList())} keep the encounter order (at some cost).
 *
 * <p>When to use: large data (tens of thousands of elements or more), CPU-heavy per-element work,
 * a source that splits well (ArrayList, arrays, IntStream.range; <em>not</em> LinkedList or
 * Stream.iterate), and no blocking I/O (it would starve the shared pool). Measure before and after.
 *
 * @author Animesh Kumar Dubey
 */
public final class ParallelStreamsExample {

    private ParallelStreamsExample() {
    }

    /**
     * Sum of squares computed sequentially.
     *
     * @param n the upper bound (inclusive)
     * @return 1^2 + 2^2 + ... + n^2
     */
    public static long sumOfSquaresSequential(int n) {
        return IntStream.rangeClosed(1, n).mapToLong(i -> (long) i * i).sum();
    }

    /**
     * Same computation in parallel: correct, because the operations are stateless and
     * {@code sum} is an associative reduction.
     *
     * @param n the upper bound (inclusive)
     * @return 1^2 + 2^2 + ... + n^2
     */
    public static long sumOfSquaresParallel(int n) {
        return IntStream.rangeClosed(1, n).parallel().mapToLong(i -> (long) i * i).sum();
    }

    /**
     * The safe way to gather results in parallel: {@code collect}, which keeps encounter order
     * for an ordered source.
     *
     * @param n how many numbers
     * @return the even numbers up to n, in order
     */
    public static List<Integer> evensCollected(int n) {
        return IntStream.rangeClosed(1, n).parallel().filter(i -> i % 2 == 0).boxed()
                .collect(Collectors.toList());
    }

    /**
     * The anti-pattern, made safe only by a synchronized list: adding to shared state from
     * {@code forEach}. The elements all arrive, but in an unpredictable order, so we sort
     * before returning (and in real code you would just use {@code collect}).
     *
     * @param n how many numbers
     * @return the even numbers up to n, sorted afterwards
     */
    public static List<Integer> evensViaSharedList(int n) {
        // A plain ArrayList here could lose elements or throw ArrayIndexOutOfBoundsException.
        List<Integer> shared = Collections.synchronizedList(new ArrayList<Integer>());
        IntStream.rangeClosed(1, n).parallel().filter(i -> i % 2 == 0).forEach(shared::add);
        List<Integer> copy = new ArrayList<>(shared);
        Collections.sort(copy);
        return copy;
    }

    /**
     * forEachOrdered keeps encounter order even on a parallel stream.
     *
     * @param n how many numbers
     * @return the numbers 1..n joined in order
     */
    public static String forEachOrdered(int n) {
        StringBuilder sb = new StringBuilder();
        // Safe: forEachOrdered processes one element at a time, in order, so no data race on sb.
        IntStream.rangeClosed(1, n).parallel().forEachOrdered(i -> sb.append(i).append(' '));
        return sb.toString().trim();
    }

    /**
     * A wrong identity breaks parallel reduce: reduce(10, +) adds 10 once per chunk.
     * We only show that the sequential result is identity + sum; the parallel result depends on
     * how many chunks the machine creates, which is precisely the bug.
     *
     * @param n the upper bound (inclusive)
     * @return the sequential result of reduce(10, Integer::sum) over 1..n
     */
    public static int wrongIdentitySequential(int n) {
        return IntStream.rangeClosed(1, n).reduce(10, Integer::sum);
    }

    /**
     * Same reduce in parallel; the result is at least the sequential one and usually larger.
     *
     * @param n the upper bound (inclusive)
     * @return the parallel result of reduce(10, Integer::sum) over 1..n (machine-dependent)
     */
    public static int wrongIdentityParallel(int n) {
        return IntStream.rangeClosed(1, n).parallel().reduce(10, Integer::sum);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Parallel streams (JEP 107, Standard in Java 8) ==");
        out.println("sum of squares 1..1000 sequential = " + sumOfSquaresSequential(1000));
        out.println("sum of squares 1..1000 parallel   = " + sumOfSquaresParallel(1000));
        out.println("parallel collect keeps order: " + evensCollected(12));
        out.println("shared synchronized list (sorted afterwards): " + evensViaSharedList(12));
        out.println("forEachOrdered: " + forEachOrdered(8));
        out.println("reduce(10, +) over 1..4 sequential = " + wrongIdentitySequential(4)
                + " (parallel adds 10 once per chunk, so its answer depends on the CPU count)");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
