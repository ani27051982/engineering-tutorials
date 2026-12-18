package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java23.vectorapi.VectorApiExample;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link VectorApiExample} (eighth incubator in Java 23). The vector loop must agree
 * with a plain scalar loop for every length, including lengths that are not a multiple of the
 * lane count, because those exercise the scalar tail.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VectorApiExampleTest {

    /** Lengths 0..70 cover empty input, the tail alone, and several full vectors plus a tail. */
    @Test
    void sumMatchesScalarForManyLengths() {
        for (int length = 0; length <= 70; length++) {
            int[] values = IntStream.rangeClosed(1, length).toArray();
            assertEquals(IntStream.of(values).sum(), VectorApiExample.sum(values), "length " + length);
        }
    }

    /** Negative numbers and int overflow behave exactly like scalar int addition. */
    @Test
    void sumWrapsLikeScalar() {
        int[] values = {Integer.MAX_VALUE, 1, -5, -7};
        assertEquals(Integer.MAX_VALUE + 1 - 5 - 7, VectorApiExample.sum(values));
    }

    /** Lane-wise a*a + b*b, including the scalar tail. */
    @Test
    void sumOfSquares() {
        assertArrayEquals(new float[] {25, 169, 2}, VectorApiExample.sumOfSquares(new float[] {3, 5, 1}, new float[] {4, 12, 1}));
        assertArrayEquals(new float[0], VectorApiExample.sumOfSquares(new float[0], new float[0]));
    }

    /** Error path: arrays of different lengths are rejected before any vector work. */
    @Test
    void sumOfSquaresRejectsMismatch() {
        assertThrows(IllegalArgumentException.class,
                () -> VectorApiExample.sumOfSquares(new float[2], new float[3]));
    }

    /** Arrays longer than a vector go through the lane-wise loop, then the scalar tail. */
    @Test
    void sumOfSquaresMatchesScalarFormulaForLongArrays() {
        for (int length : new int[] {16, 37, 100}) {
            float[] a = new float[length];
            float[] b = new float[length];
            float[] expected = new float[length];
            for (int i = 0; i < length; i++) {
                a[i] = i % 7;
                b[i] = 3 - i % 5;
                expected[i] = a[i] * a[i] + b[i] * b[i];
            }
            assertArrayEquals(expected, VectorApiExample.sumOfSquares(a, b), "length " + length);
        }
    }
}
