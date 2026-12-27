package com.tutorials.java26.preview.vectorapi;

import java.io.PrintStream;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.Vector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/**
 * Vector API (JEP 529, INCUBATOR in Java 26, eleventh incubator; module {@code jdk.incubator.vector}):
 * express SIMD computations (one instruction, several lanes) in plain Java; the JIT compiles them
 * to the CPU's vector instructions (SSE/AVX on x86, NEON/SVE on ARM) and falls back to scalar code
 * elsewhere.
 *
 * <p>The problem: auto-vectorisation by the JIT is fragile (a small change to a loop silently
 * disables it). With the Vector API the vectorisation is explicit and portable. It stays an
 * incubator until Project Valhalla's value classes arrive.
 *
 * <p>Pattern used below: process {@code SPECIES.length()} lanes per iteration, then handle the
 * leftover tail with a mask so no element is read out of bounds. Integer arithmetic keeps the
 * results identical on every CPU (floating-point sums could differ in the last bit because the
 * order of additions depends on the vector width).
 *
 * <p>Needs {@code --add-modules jdk.incubator.vector} at compile and run time; the JVM prints
 * "WARNING: Using incubator modules" at start-up. [INCUBATOR in Java 26, JEP 529]
 *
 * @author Animesh Kumar Dubey
 */
public final class VectorApiExample {

    /** The widest vector shape this CPU supports well. */
    private static final VectorSpecies<Integer> SPECIES = IntVector.SPECIES_PREFERRED;

    /** The same shape with {@code long} lanes, so half as many of them. */
    private static final VectorSpecies<Long> LONGS = SPECIES.withLanes(long.class);

    private VectorApiExample() {
    }

    /**
     * Element-wise {@code a[i] + b[i]}.
     *
     * @param a first array
     * @param b second array, same length
     * @return the sums
     * @throws IllegalArgumentException if the lengths differ
     */
    public static int[] add(int[] a, int[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("length mismatch: " + a.length + " vs " + b.length);
        }
        int[] result = new int[a.length];
        for (int i = 0; i < a.length; i += SPECIES.length()) {
            // The mask switches off lanes beyond the array end in the last iteration.
            VectorMask<Integer> mask = SPECIES.indexInRange(i, a.length);
            IntVector va = IntVector.fromArray(SPECIES, a, i, mask);
            IntVector vb = IntVector.fromArray(SPECIES, b, i, mask);
            va.add(vb).intoArray(result, i, mask);
        }
        return result;
    }

    /**
     * Dot product {@code sum(a[i] * b[i])} with lane-wise multiply and a horizontal reduction.
     *
     * <p>The product of two ints needs up to 63 bits. {@code IntVector.mul} keeps the low 32 and
     * drops the rest without a word, exactly like {@code int * int}; storing the reduced sum in a
     * {@code long} comes too late. So the lanes are widened to {@code long} before the multiply, the
     * vector form of the cast in {@code (long) a[i] * b[i]}. The sum is {@code long} arithmetic: it
     * wraps, as in the scalar loop, only when the true result does not fit a {@code long}.
     *
     * @param a first array
     * @param b second array, same length
     * @return the dot product
     */
    public static long dot(int[] a, int[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("length mismatch: " + a.length + " vs " + b.length);
        }
        LongVector sums = LongVector.zero(LONGS); // one running sum per long lane
        int i = 0;
        int upper = SPECIES.loopBound(a.length); // largest multiple of the lane count
        for (; i < upper; i += SPECIES.length()) {
            IntVector va = IntVector.fromArray(SPECIES, a, i);
            IntVector vb = IntVector.fromArray(SPECIES, b, i);
            // A full vector of ints becomes two vectors of longs: part 0 (low half) and part 1.
            for (int part = 0; part < 2; part++) {
                Vector<Long> wideA = va.convertShape(VectorOperators.I2L, LONGS, part);
                Vector<Long> wideB = vb.convertShape(VectorOperators.I2L, LONGS, part);
                sums = sums.add(wideA.mul(wideB));
            }
        }
        long sum = sums.reduceLanes(VectorOperators.ADD);
        for (; i < a.length; i++) { // scalar tail, widened by the cast
            sum += (long) a[i] * b[i];
        }
        return sum;
    }

    /**
     * Prints the walkthrough (lane count is not printed: it depends on the CPU).
     * [INCUBATOR in Java 26, JEP 529]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Vector API [INCUBATOR in Java 26, JEP 529] ==");
        int[] a = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
        int[] b = {10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 110};
        out.println("add = " + java.util.Arrays.toString(add(a, b)));
        out.println("dot = " + dot(a, b));
    }

    /**
     * Runs the demo on the console (needs --add-modules jdk.incubator.vector).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
