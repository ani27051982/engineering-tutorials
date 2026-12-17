package com.tutorials.java8.arrays;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.Random;

/**
 * Parallel array operations (JEP 103 "Parallel Array Sorting", Standard in Java 8) and the other
 * new {@link Arrays} helpers.
 *
 * <ul>
 *   <li>{@code Arrays.parallelSort}: sort-merge on the common ForkJoinPool. Same result as
 *       {@code Arrays.sort} (and stable for objects); faster on large arrays and multi-core
 *       machines. Below a threshold (8192 elements) it simply calls {@code Arrays.sort}.</li>
 *   <li>{@code Arrays.parallelPrefix}: cumulative operation in place: after it,
 *       {@code a[i] = a[0] op a[1] op ... op a[i]} (running totals, running max...). The operator
 *       must be associative.</li>
 *   <li>{@code Arrays.setAll} / {@code parallelSetAll}: fill each slot from its index.</li>
 *   <li>{@code Arrays.stream}: a stream over an array or a range of it.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ParallelArraysExample {

    private ParallelArraysExample() {
    }

    /**
     * Sorts a large random array both ways and checks they agree.
     *
     * @param size the array size
     * @param seed the random seed (fixed, so runs are reproducible)
     * @return true when parallelSort and sort produce identical arrays
     */
    public static boolean parallelSortMatchesSort(int size, long seed) {
        int[] data = new Random(seed).ints(size).toArray();
        int[] a = data.clone();
        int[] b = data.clone();
        Arrays.sort(a);
        Arrays.parallelSort(b);
        return Arrays.equals(a, b);
    }

    /**
     * Sorts a range only: elements outside [from, to) stay where they are.
     *
     * @param values the values (copied)
     * @param from start index, inclusive
     * @param to end index, exclusive
     * @return the partially sorted copy
     */
    public static int[] parallelSortRange(int[] values, int from, int to) {
        int[] copy = values.clone();
        Arrays.parallelSort(copy, from, to);
        return copy;
    }

    /**
     * Running totals with parallelPrefix.
     *
     * @param values the values (copied)
     * @return the prefix sums
     */
    public static int[] runningTotals(int[] values) {
        int[] copy = values.clone();
        Arrays.parallelPrefix(copy, Integer::sum);
        return copy;
    }

    /**
     * Running maximum with parallelPrefix (max is associative too).
     *
     * @param values the values (copied)
     * @return the prefix maxima
     */
    public static int[] runningMax(int[] values) {
        int[] copy = values.clone();
        Arrays.parallelPrefix(copy, Math::max);
        return copy;
    }

    /**
     * setAll fills by index; parallelSetAll does the same concurrently.
     *
     * @param n the size
     * @return squares of 0..n-1
     */
    public static long[] squares(int n) {
        long[] out = new long[n];
        Arrays.parallelSetAll(out, i -> (long) i * i); // each slot is independent: safe in parallel
        return out;
    }

    /**
     * Arrays.stream over a sub-range.
     *
     * @param values the values
     * @param from start index, inclusive
     * @param to end index, exclusive
     * @return the sum of the range
     */
    public static int sumRange(int[] values, int from, int to) {
        return Arrays.stream(values, from, to).sum();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Parallel array operations (JEP 103, Standard in Java 8) ==");
        out.println("parallelSort(100000 ints, seed 7) equals sort: " + parallelSortMatchesSort(100_000, 7));
        int[] v = {9, 4, 7, 1, 8, 2};
        out.println("parallelSort range [1,5) of " + Arrays.toString(v) + " = " + Arrays.toString(parallelSortRange(v, 1, 5)));
        out.println("parallelPrefix(+)   = " + Arrays.toString(runningTotals(v)));
        int[] w = {3, 1, 4, 1, 5, 9, 2, 6};
        out.println("parallelPrefix(max) of " + Arrays.toString(w) + " = " + Arrays.toString(runningMax(w)));
        out.println("parallelSetAll(i*i) = " + Arrays.toString(squares(6)));
        out.println("Arrays.stream(v, 2, 5).sum() = " + sumRange(v, 2, 5));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
