package unit.algorithms.divideandconquer.strassen;

import algorithms.divideandconquer.strassen.Strassen;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link Strassen}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StrassenTest {

    @Test
    void oneByOneAndTwoByTwo() {
        assertArrayEquals(new long[][] {{-12}}, Strassen.strassen(new int[][] {{3}}, new int[][] {{-4}}));
        assertArrayEquals(new long[][] {{19, 22}, {43, 50}},
                Strassen.strassen(new int[][] {{1, 2}, {3, 4}}, new int[][] {{5, 6}, {7, 8}}));
    }

    @Test
    void paddingIsStripped() {
        int[][] a = {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}};
        assertArrayEquals(new long[][] {{30, 36, 42}, {66, 81, 96}, {102, 126, 150}}, Strassen.strassen(a, a));
    }

    @Test
    void rectangularShapes() {
        assertArrayEquals(new long[][] {{32}}, Strassen.strassen(new int[][] {{1, 2, 3}}, new int[][] {{4}, {5}, {6}}));
        assertArrayEquals(new long[][] {{4, 5}, {8, 10}}, Strassen.strassen(new int[][] {{1}, {2}}, new int[][] {{4, 5}}));
        assertArrayEquals(new long[][] {{58, 64}, {139, 154}},
                Strassen.strassen(new int[][] {{1, 2, 3}, {4, 5, 6}}, new int[][] {{7, 8}, {9, 10}, {11, 12}}));
    }

    @Test
    void agreesWithNaiveOnRandomMatrices() {
        Random random = new Random(13);
        for (int round = 0; round < 40; round++) {
            int r = 1 + random.nextInt(9);
            int inner = 1 + random.nextInt(9);
            int c = 1 + random.nextInt(9);
            long[][] a = new long[r][inner];
            long[][] b = new long[inner][c];
            for (long[] row : a) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = random.nextInt(21) - 10;
                }
            }
            for (long[] row : b) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = random.nextInt(21) - 10;
                }
            }
            assertArrayEquals(Strassen.naiveMultiply(a, b), Strassen.strassen(a, b));
        }
    }

    @Test
    void rejectsBadMatrices() {
        assertThrows(IllegalArgumentException.class, () -> Strassen.strassen(new int[][] {}, new int[][] {{1}}));
        assertThrows(IllegalArgumentException.class, () -> Strassen.strassen(new int[][] {{}}, new int[][] {{1}}));
        assertThrows(IllegalArgumentException.class, () -> Strassen.strassen(new int[][] {{1, 2}, {3}}, new int[][] {{1}, {2}}));
        assertThrows(IllegalArgumentException.class, () -> Strassen.strassen(new int[][] {{1, 2}}, new int[][] {{1, 2}}));
        assertThrows(IllegalArgumentException.class, () -> Strassen.naiveMultiply(new long[][] {{1}}, new long[][] {}));
    }
}
