package com.tutorials.java9.arrays;

import java.io.PrintStream;
import java.util.Arrays;

/**
 * {@link Arrays} additions in Java 9 (Standard): range-based {@code equals}, lexicographic
 * {@code compare} (and {@code compareUnsigned}), and {@code mismatch}.
 *
 * <ul>
 *   <li>{@code Arrays.equals(a, aFrom, aTo, b, bFrom, bTo)}: compare slices without copying.</li>
 *   <li>{@code Arrays.compare(a, b)}: lexicographic order, so arrays can be sorted or used as keys
 *       of a TreeMap via {@code Arrays::compare}. A proper prefix is smaller.</li>
 *   <li>{@code Arrays.compareUnsigned(byte[], byte[])}: treats bytes as 0..255 (as protocols and
 *       hash digests do).</li>
 *   <li>{@code Arrays.mismatch(a, b)}: index of the first difference, or -1 if equal. Built on
 *       vectorised intrinsics, so it is fast.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ArraysAdditionsExample {

    private ArraysAdditionsExample() {
    }

    /**
     * Do two arrays share a slice?
     *
     * @param a first array
     * @param b second array
     * @return whether a[1..3) equals b[0..2)
     */
    public static boolean sliceEquals(int[] a, int[] b) {
        return Arrays.equals(a, 1, 3, b, 0, 2);
    }

    /**
     * Lexicographic comparison, reduced to its sign.
     *
     * @param a first
     * @param b second
     * @return -1, 0 or 1
     */
    public static int compareSign(int[] a, int[] b) {
        return Integer.signum(Arrays.compare(a, b));
    }

    /**
     * Signed vs unsigned byte comparison: (byte) 0xFF is -1 signed, 255 unsigned.
     *
     * @return both signs for {0xFF} vs {0x01}
     */
    public static String signedVersusUnsigned() {
        byte[] high = {(byte) 0xFF};
        byte[] low = {0x01};
        return "compare=" + Integer.signum(Arrays.compare(high, low))
                + ", compareUnsigned=" + Integer.signum(Arrays.compareUnsigned(high, low));
    }

    /**
     * First differing index.
     *
     * @param a first text
     * @param b second text
     * @return mismatch index on the char arrays, -1 if equal
     */
    public static int firstDifference(String a, String b) {
        return Arrays.mismatch(a.toCharArray(), b.toCharArray());
    }

    /**
     * Sorting arrays with Arrays::compare as the comparator.
     *
     * @return sorted int arrays
     */
    public static String sortArrays() {
        int[][] versions = {{1, 10}, {1, 2, 1}, {1, 2}, {0, 9}};
        Arrays.sort(versions, Arrays::compare);
        return Arrays.deepToString(versions);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Arrays additions (Standard in Java 9) ==");
        out.println("equals([9,1,2,9][1..3), [1,2,7][0..2)) = " + sliceEquals(new int[] {9, 1, 2, 9}, new int[] {1, 2, 7}));
        out.println("compare([1,2],[1,3]) = " + compareSign(new int[] {1, 2}, new int[] {1, 3})
                + ", compare([1,2],[1,2,0]) = " + compareSign(new int[] {1, 2}, new int[] {1, 2, 0})
                + ", compare([2],[1,9]) = " + compareSign(new int[] {2}, new int[] {1, 9}));
        out.println(signedVersusUnsigned());
        out.println("mismatch(\"release\", \"relearn\") = " + firstDifference("release", "relearn")
                + ", mismatch(\"same\", \"same\") = " + firstDifference("same", "same")
                + ", mismatch(\"abc\", \"ab\") = " + firstDifference("abc", "ab"));
        out.println("sort versions with Arrays::compare: " + sortArrays());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
