package regression.datastructures;

import datastructures.matrix.Matrix;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Named regression tests for {@link Matrix}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MatrixNamedBugsTest {

    /** Without the single-row/column guards the last row or column was walked twice. */
    @Test
    void spiralSingleRowOrColumnNotRepeated() {
        Matrix wide = Matrix.of(new int[][] {{1, 2, 3, 4}, {5, 6, 7, 8}, {9, 10, 11, 12}});
        assertEquals(List.of(1, 2, 3, 4, 8, 12, 11, 10, 9, 5, 6, 7), wide.spiralOrder());
        Matrix tall = Matrix.of(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}, {10, 11, 12}});
        assertEquals(List.of(1, 2, 3, 6, 9, 12, 11, 10, 7, 4, 5, 8), tall.spiralOrder());
    }

    /** Rotating into a same-shaped array (only right for squares) broke 2 x 3 inputs. */
    @Test
    void rotateClockwiseRectangularSwapsDimensions() {
        Matrix m = Matrix.of(new int[][] {{1, 2, 3}, {4, 5, 6}});
        assertArrayEquals(new int[][] {{4, 1}, {5, 2}, {6, 3}}, m.rotateClockwise().toArray());
    }

    /** Checking rows(a) == rows(b) instead of cols(a) == rows(b) accepted 2x3 * 2x3. */
    @Test
    void multiplyChecksInnerDimensions() {
        Matrix a = Matrix.of(new int[][] {{1, 2, 3}, {4, 5, 6}});
        assertThrows(IllegalArgumentException.class, () -> a.multiply(a));
        assertArrayEquals(new int[][] {{14, 32}, {32, 77}}, a.multiply(a.transpose()).toArray());
    }
}
