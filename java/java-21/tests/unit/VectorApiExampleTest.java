package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java21.vectorapi.VectorApiExample;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link VectorApiExample} (INCUBATOR in Java 21, JEP 448): the vector result
 * must equal the scalar result for every length, including lengths shorter than one vector.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VectorApiExampleTest {

    /** Lengths around typical lane counts (4, 8, 16) exercise both the vector loop and the tail. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 3, 4, 7, 8, 15, 16, 17, 100})
    void vectorSumMatchesScalarSum(int length) {
        int[] values = IntStream.range(0, length).map(i -> i * 3 - 7).toArray();
        assertEquals(IntStream.of(values).sum(), VectorApiExample.sum(values));
    }

    /** Lane-wise a*a + b*b matches the scalar formula. */
    @Test
    void sumOfSquaresElementWise() {
        assertArrayEquals(new float[] {2f, 8f, 18f}, VectorApiExample.sumOfSquares(
                new float[] {1, 2, 3}, new float[] {1, 2, 3}));
    }

    /** Arrays longer than a vector also go through the lane-wise loop, then the scalar tail. */
    @ParameterizedTest
    @ValueSource(ints = {16, 37, 100})
    void sumOfSquaresMatchesScalarFormulaForLongArrays(int length) {
        float[] a = new float[length];
        float[] b = new float[length];
        float[] expected = new float[length];
        for (int i = 0; i < length; i++) {
            a[i] = i % 7;
            b[i] = 3 - i % 5;
            expected[i] = a[i] * a[i] + b[i] * b[i];
        }
        assertArrayEquals(expected, VectorApiExample.sumOfSquares(a, b));
    }

    /** Error path: arrays of different lengths are rejected. */
    @Test
    void mismatchedLengthsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> VectorApiExample.sumOfSquares(new float[1], new float[2]));
    }
}
