package algorithms.divideandconquer.strassen;

import java.util.Arrays;

/**
 * Strassen's matrix multiplication: seven recursive half-size products instead of eight.
 * O(n^log2(7)) ~ O(n^2.81) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class Strassen {

    private Strassen() {
        // static helpers only
    }

    /**
     * The product {@code a x b} ({@code rows(a) x cols(b)}), computed with Strassen's method.
     *
     * <p>Both operands are zero-padded to {@code s x s}, where {@code s} is the smallest power of
     * two {@code >=} every dimension, so they split evenly into quadrants at every level. With
     * {@code A = [A11 A12; A21 A22]} and {@code B} likewise:
     * <pre>
     * M1 = (A11 + A22)(B11 + B22)   M5 = (A11 + A12) B22
     * M2 = (A21 + A22) B11          M6 = (A21 - A11)(B11 + B12)
     * M3 = A11 (B12 - B22)          M7 = (A12 - A22)(B21 + B22)
     * M4 = A22 (B21 - B11)
     * C11 = M1 + M4 - M5 + M7       C12 = M3 + M5
     * C21 = M2 + M4                 C22 = M1 - M2 + M3 + M6
     * </pre>
     * T(n) = 7T(n/2) + O(n^2) gives O(n^log2(7)) ~ O(n^2.81), versus O(n^3) for the naive
     * triple loop. The recursion goes all the way down to 1x1 (no cut-over) so every step is
     * visible; real implementations switch to the naive product below ~64 because Strassen's
     * extra additions and allocations dominate on small blocks. Finally the padding is cut away.
     * Entries are {@code long}; there is no overflow check.
     *
     * @param a left matrix, non-empty and rectangular (not modified)
     * @param b right matrix, non-empty and rectangular, {@code rows(b) == cols(a)}
     * @return the product
     * @throws IllegalArgumentException if a matrix is empty ({@code {}} or {@code {{}}}), ragged,
     *                                  or {@code cols(a) != rows(b)}
     */
    public static long[][] strassen(long[][] a, long[][] b) {
        checkRectangle(a, "a");
        checkRectangle(b, "b");
        if (a[0].length != b.length) {
            throw new IllegalArgumentException("cols(a) = " + a[0].length + " but rows(b) = " + b.length);
        }
        int rows = a.length;
        int cols = b[0].length;
        int size = 1;
        while (size < Math.max(rows, Math.max(a[0].length, cols))) {
            size *= 2;
        }
        long[][] full = multiply(pad(a, size), pad(b, size));
        long[][] out = new long[rows][];
        for (int i = 0; i < rows; i++) {
            out[i] = Arrays.copyOf(full[i], cols); // strip the padding
        }
        return out;
    }

    /**
     * Convenience overload for {@code int} matrices; see {@link #strassen(long[][], long[][])}.
     *
     * @param a left matrix
     * @param b right matrix
     * @return the product, with {@code long} entries
     * @throws IllegalArgumentException as for {@link #strassen(long[][], long[][])}
     */
    public static long[][] strassen(int[][] a, int[][] b) {
        return strassen(toLong(a), toLong(b));
    }

    /**
     * The naive O(n^3) product, used as the reference that Strassen must agree with.
     *
     * @param a left matrix, non-empty and rectangular
     * @param b right matrix, non-empty and rectangular, {@code rows(b) == cols(a)}
     * @return the product
     * @throws IllegalArgumentException under the same conditions as {@link #strassen(long[][], long[][])}
     */
    public static long[][] naiveMultiply(long[][] a, long[][] b) {
        checkRectangle(a, "a");
        checkRectangle(b, "b");
        if (a[0].length != b.length) {
            throw new IllegalArgumentException("cols(a) = " + a[0].length + " but rows(b) = " + b.length);
        }
        long[][] c = new long[a.length][b[0].length];
        for (int i = 0; i < a.length; i++) {
            for (int k = 0; k < b.length; k++) {
                for (int j = 0; j < b[0].length; j++) {
                    c[i][j] += a[i][k] * b[k][j];
                }
            }
        }
        return c;
    }

    /** Strassen on two n x n matrices, n a power of two. */
    private static long[][] multiply(long[][] x, long[][] y) {
        int n = x.length;
        if (n == 1) {
            return new long[][] {{x[0][0] * y[0][0]}};
        }
        int h = n / 2;
        long[][] a11 = quadrant(x, 0, 0, h);
        long[][] a12 = quadrant(x, 0, h, h);
        long[][] a21 = quadrant(x, h, 0, h);
        long[][] a22 = quadrant(x, h, h, h);
        long[][] b11 = quadrant(y, 0, 0, h);
        long[][] b12 = quadrant(y, 0, h, h);
        long[][] b21 = quadrant(y, h, 0, h);
        long[][] b22 = quadrant(y, h, h, h);
        long[][] m1 = multiply(add(a11, a22), add(b11, b22));
        long[][] m2 = multiply(add(a21, a22), b11);
        long[][] m3 = multiply(a11, subtract(b12, b22));
        long[][] m4 = multiply(a22, subtract(b21, b11));
        long[][] m5 = multiply(add(a11, a12), b22);
        long[][] m6 = multiply(subtract(a21, a11), add(b11, b12));
        long[][] m7 = multiply(subtract(a12, a22), add(b21, b22));
        long[][] c11 = add(subtract(add(m1, m4), m5), m7);
        long[][] c12 = add(m3, m5);
        long[][] c21 = add(m2, m4);
        long[][] c22 = add(add(subtract(m1, m2), m3), m6);
        long[][] c = new long[n][n];
        for (int i = 0; i < h; i++) {
            for (int j = 0; j < h; j++) {
                c[i][j] = c11[i][j];
                c[i][j + h] = c12[i][j];
                c[i + h][j] = c21[i][j];
                c[i + h][j + h] = c22[i][j];
            }
        }
        return c;
    }

    private static long[][] quadrant(long[][] m, int row, int col, int h) {
        long[][] q = new long[h][h];
        for (int i = 0; i < h; i++) {
            System.arraycopy(m[row + i], col, q[i], 0, h);
        }
        return q;
    }

    private static long[][] add(long[][] x, long[][] y) {
        long[][] z = new long[x.length][x.length];
        for (int i = 0; i < x.length; i++) {
            for (int j = 0; j < x.length; j++) {
                z[i][j] = x[i][j] + y[i][j];
            }
        }
        return z;
    }

    private static long[][] subtract(long[][] x, long[][] y) {
        long[][] z = new long[x.length][x.length];
        for (int i = 0; i < x.length; i++) {
            for (int j = 0; j < x.length; j++) {
                z[i][j] = x[i][j] - y[i][j];
            }
        }
        return z;
    }

    private static long[][] pad(long[][] m, int size) {
        long[][] p = new long[size][size];
        for (int i = 0; i < m.length; i++) {
            System.arraycopy(m[i], 0, p[i], 0, m[i].length);
        }
        return p;
    }

    private static long[][] toLong(int[][] m) {
        long[][] out = new long[m.length][];
        for (int i = 0; i < m.length; i++) {
            out[i] = Arrays.stream(m[i]).asLongStream().toArray();
        }
        return out;
    }

    private static void checkRectangle(long[][] m, String name) {
        if (m.length == 0 || m[0].length == 0) {
            throw new IllegalArgumentException(name + " must be non-empty");
        }
        for (long[] row : m) {
            if (row.length != m[0].length) {
                throw new IllegalArgumentException(name + " has rows of different lengths");
            }
        }
    }

    /**
     * Demo of Strassen's multiplication: a 2x2 product built from seven half-size products, a
     * non-square product (zero-padded to a power of two and cut back), agreement with the naive
     * product, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.divideandconquer.strassen.Strassen}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Strassen ==");
        int[][] a = {{1, 2}, {3, 4}};
        int[][] b = {{5, 6}, {7, 8}};
        System.out.println("strassen(" + Arrays.deepToString(a) + ", " + Arrays.deepToString(b) + ") -> " + Arrays.deepToString(strassen(a, b)));
        // 2x3 times 3x2: both are padded to 4x4 so every level splits evenly into quadrants.
        int[][] c = {{1, 2, 3}, {4, 5, 6}};
        int[][] d = {{7, 8}, {9, 10}, {11, 12}};
        long[][] product = strassen(c, d);
        System.out.println("strassen(2x3, 3x2) -> " + Arrays.deepToString(product));
        long[][] naive = naiveMultiply(new long[][] {{1, 2, 3}, {4, 5, 6}}, new long[][] {{7, 8}, {9, 10}, {11, 12}});
        System.out.println("naiveMultiply(2x3, 3x2) -> " + Arrays.deepToString(naive) + ", same: " + Arrays.deepEquals(product, naive));
        // Edge case: 1x1 matrices are the recursion's base case.
        System.out.println("strassen([[6]], [[7]]) -> " + Arrays.deepToString(strassen(new int[][] {{6}}, new int[][] {{7}})));
        try {
            strassen(c, a);
        } catch (IllegalArgumentException e) {
            System.out.println("strassen(2x3, 2x2) -> error: " + e.getMessage());
        }
    }
}
