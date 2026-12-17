package unit.datastructures.matrix;

import datastructures.matrix.Matrix;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link Matrix}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MatrixTest {

    private static final Matrix EMPTY = Matrix.of(new int[0][]);
    private static final Matrix A = Matrix.of(new int[][] {{1, 2, 3}, {4, 5, 6}});

    @Test
    @DisplayName("invalid shapes are rejected when the matrix is created")
    void validation() {
        assertThrows(IllegalArgumentException.class, () -> Matrix.of(new int[][] {{}}));
        assertThrows(IllegalArgumentException.class, () -> Matrix.of(new int[][] {{1, 2}, {3}}));
        assertEquals(0, EMPTY.rows());
        assertEquals(0, EMPTY.cols());
    }

    @Test
    void immutability() {
        int[][] rows = {{1, 2}};
        Matrix m = Matrix.of(rows);
        rows[0][0] = 99;
        m.toArray()[0][1] = 99;
        assertArrayEquals(new int[][] {{1, 2}}, m.toArray());
        assertEquals(1, m.get(0, 0));
    }

    @Test
    void add() {
        assertEquals(Matrix.of(new int[][] {{2, 4, 6}, {8, 10, 12}}), A.add(A));
        assertEquals(EMPTY, EMPTY.add(EMPTY));
        assertThrows(IllegalArgumentException.class, () -> A.add(A.transpose()));
        assertThrows(IllegalArgumentException.class, () -> A.add(EMPTY));
        Matrix big = Matrix.of(new int[][] {{Integer.MAX_VALUE}});
        assertThrows(ArithmeticException.class, () -> big.add(big));
    }

    @Test
    void multiply() {
        Matrix b = Matrix.of(new int[][] {{7, 8}, {9, 10}, {11, 12}});
        assertEquals(Matrix.of(new int[][] {{58, 64}, {139, 154}}), A.multiply(b));
        assertEquals(Matrix.of(new int[][] {{32}}), Matrix.of(new int[][] {{1, 2, 3}})
                .multiply(Matrix.of(new int[][] {{4}, {5}, {6}})));
        assertEquals(EMPTY, EMPTY.multiply(EMPTY));
        assertThrows(IllegalArgumentException.class, () -> A.multiply(A));
        assertThrows(IllegalArgumentException.class, () -> EMPTY.multiply(A));
        Matrix identity = Matrix.of(new int[][] {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}});
        assertEquals(A, A.multiply(identity));
    }

    @Test
    void transposeAndRotate() {
        assertArrayEquals(new int[][] {{1, 4}, {2, 5}, {3, 6}}, A.transpose().toArray());
        assertArrayEquals(new int[][] {{4, 1}, {5, 2}, {6, 3}}, A.rotateClockwise().toArray());
        assertEquals(A, A.transpose().transpose());
        Matrix r = A;
        for (int i = 0; i < 4; i++) {
            r = r.rotateClockwise();
        }
        assertEquals(A, r);
        assertEquals(EMPTY, EMPTY.transpose());
        assertEquals(EMPTY, EMPTY.rotateClockwise());
    }

    @Test
    void spiralOrder() {
        assertEquals(List.of(1, 2, 3, 6, 5, 4), A.spiralOrder());
        assertEquals(List.of(1, 2, 3, 6, 9, 8, 7, 4, 5),
                Matrix.of(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}}).spiralOrder());
        assertEquals(List.of(1, 2, 3), Matrix.of(new int[][] {{1, 2, 3}}).spiralOrder());
        assertEquals(List.of(1, 2, 3), Matrix.of(new int[][] {{1}, {2}, {3}}).spiralOrder());
        assertEquals(List.of(), EMPTY.spiralOrder());
    }

    @Test
    @DisplayName("spiral order visits every cell exactly once for every shape up to 6 x 6")
    void spiralVisitsEveryCellOnce() {
        for (int m = 1; m <= 6; m++) {
            for (int n = 1; n <= 6; n++) {
                int[][] rows = new int[m][n];
                for (int i = 0; i < m; i++) {
                    for (int j = 0; j < n; j++) {
                        rows[i][j] = i * n + j;
                    }
                }
                List<Integer> order = Matrix.of(rows).spiralOrder();
                assertEquals(m * n, order.size());
                assertEquals(m * n, order.stream().distinct().count());
            }
        }
    }

    @Test
    void searchSorted() {
        Matrix m = Matrix.of(new int[][] {{1, 4, 7, 11}, {2, 5, 8, 12}, {3, 6, 9, 16}});
        assertArrayEquals(new int[] {1, 1}, m.searchSorted(5));
        assertArrayEquals(new int[] {2, 3}, m.searchSorted(16));
        assertArrayEquals(new int[] {0, 0}, m.searchSorted(1));
        assertArrayEquals(new int[] {-1, -1}, m.searchSorted(10));
        assertArrayEquals(new int[] {-1, -1}, m.searchSorted(0));
        assertArrayEquals(new int[] {-1, -1}, EMPTY.searchSorted(1));
        Matrix dup = Matrix.of(new int[][] {{1, 2, 2}, {2, 2, 3}});
        assertArrayEquals(new int[] {0, 2}, dup.searchSorted(2)); // first cell the walk meets
    }

    @Test
    @DisplayName("search agrees with a full scan on random sorted matrices")
    void searchMatchesScan() {
        Random random = new Random(10);
        for (int round = 0; round < 100; round++) {
            int m = 1 + random.nextInt(5);
            int n = 1 + random.nextInt(5);
            int[][] rows = new int[m][n];
            for (int i = 0; i < m; i++) {
                for (int j = 0; j < n; j++) {
                    int floor = Math.max(i > 0 ? rows[i - 1][j] : 0, j > 0 ? rows[i][j - 1] : 0);
                    rows[i][j] = floor + random.nextInt(3);
                }
            }
            Matrix matrix = Matrix.of(rows);
            for (int target = -1; target <= rows[m - 1][n - 1] + 1; target++) {
                int[] found = matrix.searchSorted(target);
                boolean present = false;
                for (int[] row : rows) {
                    for (int v : row) {
                        present |= v == target;
                    }
                }
                if (present) {
                    assertEquals(target, rows[found[0]][found[1]]);
                } else {
                    assertArrayEquals(new int[] {-1, -1}, found);
                }
            }
        }
    }
}
