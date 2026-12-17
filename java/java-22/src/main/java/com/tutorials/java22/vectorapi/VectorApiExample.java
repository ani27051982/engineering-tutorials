package com.tutorials.java22.vectorapi;

import java.io.PrintStream;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/**
 * Vector API (JEP 460, <strong>seventh INCUBATOR in Java 22</strong>, module
 * {@code jdk.incubator.vector}): express SIMD computations that the JIT compiles to vector
 * instructions (SSE/AVX on x64, NEON/SVE on ARM).
 *
 * <p>The JIT's auto-vectorizer only handles simple loops. The Vector API lets you write the
 * vectorized loop yourself, portably: a {@link VectorSpecies} says how many lanes fit in the
 * hardware register ({@code SPECIES_PREFERRED}); you process the array in chunks of that many
 * lanes, then handle the leftover "tail" with scalar code (or a mask).
 *
 * <p>Incubator modules must be added explicitly: {@code --add-modules jdk.incubator.vector} at
 * compile and run time (see pom.xml). It will stay incubating until Project Valhalla's value types
 * land, so the API is re-incubated release after release.
 *
 * <p>The lane count depends on the CPU, so the demo prints only results, which are identical on
 * every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class VectorApiExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[INCUBATOR in Java 22 (seventh incubator), JEP 460]";

    /** The widest int vector shape the CPU supports. */
    private static final VectorSpecies<Integer> INTS = IntVector.SPECIES_PREFERRED;

    /** The widest float vector shape the CPU supports. */
    private static final VectorSpecies<Float> FLOATS = FloatVector.SPECIES_PREFERRED;

    private VectorApiExample() {
    }

    /**
     * Sums an int array with vector adds plus a scalar tail.
     *
     * @param values the values
     * @return their sum
     */
    public static int sum(int[] values) {
        int i = 0;
        int total = 0;
        // loopBound rounds the length down to a multiple of the lane count.
        int upper = INTS.loopBound(values.length);
        for (; i < upper; i += INTS.length()) {
            IntVector chunk = IntVector.fromArray(INTS, values, i);
            total += chunk.reduceLanes(VectorOperators.ADD); // horizontal add of all lanes
        }
        for (; i < values.length; i++) { // scalar tail
            total += values[i];
        }
        return total;
    }

    /**
     * Computes {@code c[i] = a[i] * a[i] + b[i] * b[i]} element-wise.
     *
     * @param a first input
     * @param b second input (same length)
     * @return the result array
     * @throws IllegalArgumentException if the lengths differ
     */
    public static float[] sumOfSquares(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("length mismatch: " + a.length + " vs " + b.length);
        }
        float[] c = new float[a.length];
        int i = 0;
        for (; i < FLOATS.loopBound(a.length); i += FLOATS.length()) {
            FloatVector va = FloatVector.fromArray(FLOATS, a, i);
            FloatVector vb = FloatVector.fromArray(FLOATS, b, i);
            va.mul(va).add(vb.mul(vb)).intoArray(c, i); // lane-wise, no loop over lanes
        }
        for (; i < a.length; i++) {
            c[i] = a[i] * a[i] + b[i] * b[i];
        }
        return c;
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Vector API " + STATUS + " ==");
        int[] values = new int[37]; // deliberately not a multiple of any lane count
        for (int i = 0; i < values.length; i++) {
            values[i] = i + 1;
        }
        out.println("sum(1..37) = " + sum(values));
        out.println("sumOfSquares([3,5], [4,12]) = "
                + java.util.Arrays.toString(sumOfSquares(new float[] {3, 5}, new float[] {4, 12})));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
