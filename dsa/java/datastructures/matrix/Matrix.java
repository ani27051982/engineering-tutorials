package datastructures.matrix;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * An immutable integer matrix with the classic operations: add, multiply, transpose, rotate 90°
 * clockwise, spiral order, and search in a matrix whose rows and columns are sorted.
 *
 * <p>A <b>valid matrix</b> is either 0 × 0 (no rows) or a non-empty list of non-empty rows of
 * equal length. A list holding one empty row ({@code [[]]}) and ragged rows are rejected when
 * the matrix is created, so every operation can trust its shape. Results are new matrices; a
 * 0 × 0 result has no rows.
 *
 * <p>Arithmetic uses {@link Math#addExact} and {@link Math#multiplyExact}: an {@code int}
 * overflow throws {@link ArithmeticException} instead of silently wrapping around.
 *
 * <p>Complexity for an m × n matrix: add, transpose, rotateClockwise, spiralOrder O(mn);
 * multiply (m × k by k × n) O(mnk) (the divide-and-conquer lesson covers Strassen's
 * O(n^2.81)); searchSorted O(m + n). Space: each result is a new O(mn) array.
 *
 * @author Animesh Kumar Dubey
 */
public final class Matrix {

    private final int[][] cells;
    private final int rows;
    private final int cols;

    private Matrix(int[][] cells) {
        this.cells = cells;
        this.rows = cells.length;
        this.cols = rows == 0 ? 0 : cells[0].length;
    }

    /**
     * Creates a matrix from its rows, copying them. O(mn).
     *
     * @param rows the rows; {@code new int[0][]} is the 0 × 0 matrix
     * @return the matrix
     * @throws IllegalArgumentException if a row is empty or the rows differ in length
     */
    public static Matrix of(int[][] rows) {
        if (rows.length > 0) {
            int width = rows[0].length;
            if (width == 0) {
                throw new IllegalArgumentException("rows must not be empty (use no rows for 0 x 0)");
            }
            for (int i = 1; i < rows.length; i++) {
                if (rows[i].length != width) {
                    throw new IllegalArgumentException(
                            "ragged matrix: row " + i + " has " + rows[i].length + " columns, expected " + width);
                }
            }
        }
        int[][] copy = new int[rows.length][];
        for (int i = 0; i < rows.length; i++) {
            copy[i] = rows[i].clone(); // defensive copy keeps the matrix immutable
        }
        return new Matrix(copy);
    }

    /**
     * Number of rows m. O(1).
     *
     * @return m
     */
    public int rows() {
        return rows;
    }

    /**
     * Number of columns n. O(1).
     *
     * @return n
     */
    public int cols() {
        return cols;
    }

    /**
     * The entry in row {@code i}, column {@code j}. O(1).
     *
     * @param i row index
     * @param j column index
     * @return the entry
     * @throws IndexOutOfBoundsException if an index is out of range
     */
    public int get(int i, int j) {
        return cells[i][j];
    }

    /**
     * The rows as a new array (a copy: changing it does not change the matrix). O(mn).
     *
     * @return the rows
     */
    public int[][] toArray() {
        int[][] copy = new int[rows][];
        for (int i = 0; i < rows; i++) {
            copy[i] = cells[i].clone();
        }
        return copy;
    }

    /**
     * Element-wise sum. O(mn).
     *
     * @param other a matrix of the same shape
     * @return {@code this + other}
     * @throws IllegalArgumentException if the shapes differ
     * @throws ArithmeticException      on int overflow
     */
    public Matrix add(Matrix other) {
        if (rows != other.rows || cols != other.cols) {
            throw new IllegalArgumentException("cannot add " + shape() + " and " + other.shape());
        }
        int[][] out = new int[rows][cols];
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                out[i][j] = Math.addExact(cells[i][j], other.cells[i][j]);
            }
        }
        return new Matrix(out);
    }

    /**
     * Matrix product: (m × k) · (k × n) gives m × n with
     * {@code out[i][j] = sum over t of this[i][t] * other[t][j]}. The INNER dimensions must
     * agree: the columns of {@code this} pair up with the rows of {@code other}. The i-t-j loop
     * order reads both inputs row by row, which is friendlier to the cache than i-j-t.
     * {@code [] · []} is {@code []}. O(mnk).
     *
     * @param other the right-hand factor
     * @return {@code this · other}
     * @throws IllegalArgumentException if {@code cols() != other.rows()}
     * @throws ArithmeticException      on int overflow
     */
    public Matrix multiply(Matrix other) {
        if (cols != other.rows) {
            throw new IllegalArgumentException("cannot multiply " + shape() + " by " + other.shape()
                    + ": inner dimensions differ");
        }
        int[][] out = new int[rows][other.cols];
        for (int i = 0; i < rows; i++) {
            for (int t = 0; t < cols; t++) {
                int a = cells[i][t];
                for (int j = 0; j < other.cols; j++) {
                    out[i][j] = Math.addExact(out[i][j], Math.multiplyExact(a, other.cells[t][j]));
                }
            }
        }
        return new Matrix(out);
    }

    /**
     * Rows become columns: an m × n matrix gives n × m with {@code out[j][i] = this[i][j]}.
     * O(mn).
     *
     * @return the transpose
     */
    public Matrix transpose() {
        int[][] out = new int[cols][rows];
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                out[j][i] = cells[i][j];
            }
        }
        return new Matrix(out);
    }

    /**
     * A NEW matrix rotated 90° clockwise: m × n becomes n × m with
     * {@code out[j][m - 1 - i] = this[i][j]} (the first row becomes the last column). For a
     * rectangle the dimensions swap, so the in-place "transpose then reverse each row" trick
     * only works for squares. O(mn).
     *
     * @return the rotated matrix
     */
    public Matrix rotateClockwise() {
        int[][] out = new int[cols][rows];
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                out[j][rows - 1 - i] = cells[i][j];
            }
        }
        return new Matrix(out);
    }

    /**
     * The entries in spiral order: top row left to right, right column downwards, bottom row
     * right to left, left column upwards, then the same on the inner rectangle. Four shrinking
     * bounds track the unvisited rectangle; when only one row or one column is left it is walked
     * ONCE (without the checks, the bottom/left passes would revisit it). O(mn).
     *
     * @return the entries in spiral order
     */
    public List<Integer> spiralOrder() {
        List<Integer> out = new ArrayList<>(rows * cols);
        int top = 0;
        int bottom = rows - 1;
        int left = 0;
        int right = cols - 1;
        while (top <= bottom && left <= right) {
            for (int j = left; j <= right; j++) {
                out.add(cells[top][j]);
            }
            for (int i = top + 1; i <= bottom; i++) {
                out.add(cells[i][right]);
            }
            if (top < bottom) { // a separate bottom row exists
                for (int j = right - 1; j >= left; j--) {
                    out.add(cells[bottom][j]);
                }
            }
            if (left < right) { // a separate left column exists
                for (int i = bottom - 1; i > top; i--) {
                    out.add(cells[i][left]);
                }
            }
            top++;
            bottom--;
            left++;
            right--;
        }
        return out;
    }

    /**
     * Finds {@code target} in a matrix whose rows AND columns are ascending, with the staircase
     * walk: start at the top-right corner; if the entry equals the target return it; if it is
     * larger, nothing below it in this column can match, so move left; otherwise nothing to its
     * left in this row can match, so move down. Each step discards a row or a column. With
     * duplicates it returns the first position this walk meets. O(m + n).
     *
     * @param target the value to find
     * @return {@code {row, col}}, or {@code {-1, -1}} if absent
     */
    public int[] searchSorted(int target) {
        int i = 0;
        int j = cols - 1;
        while (i < rows && j >= 0) {
            int value = cells[i][j];
            if (value == target) {
                return new int[] {i, j};
            }
            if (value > target) {
                j--;
            } else {
                i++;
            }
        }
        return new int[] {-1, -1};
    }

    /**
     * Two matrices are equal when they have the same shape and entries.
     *
     * @param o the other object
     * @return {@code true} if equal
     */
    @Override
    public boolean equals(Object o) {
        return o instanceof Matrix other && Arrays.deepEquals(cells, other.cells);
    }

    /**
     * Consistent with {@link #equals}.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return Arrays.deepHashCode(cells);
    }

    /**
     * The rows, e.g. {@code [[1, 2], [3, 4]]}.
     *
     * @return a readable form
     */
    @Override
    public String toString() {
        return Arrays.deepToString(cells);
    }

    private String shape() {
        return rows + "x" + cols;
    }

    /**
     * Demo of the matrix lesson: element access, add, multiply, transpose, rotation, spiral
     * order and the staircase search in a sorted matrix, then an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.matrix.Matrix}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Matrix ==");
        Matrix a = Matrix.of(new int[][] {{1, 2, 3}, {4, 5, 6}});
        System.out.println("a = " + a + " (" + a.rows() + "x" + a.cols() + "), a.get(1, 2) -> " + a.get(1, 2));
        System.out.println("a + a -> " + a.add(a));
        System.out.println("transpose(a) -> " + a.transpose());
        // (2x3) * (3x2) = 2x2: the inner dimensions must match.
        System.out.println("a * transpose(a) -> " + a.multiply(a.transpose()));
        System.out.println("rotateClockwise(a) -> " + a.rotateClockwise());
        System.out.println("spiralOrder(a) -> " + a.spiralOrder());
        Matrix sorted = Matrix.of(new int[][] {{1, 4, 7}, {2, 5, 8}, {3, 6, 9}});
        // Rows and columns ascending: start top-right and step left or down, O(rows + cols).
        System.out.println("searchSorted(6) in " + sorted + " -> " + Arrays.toString(sorted.searchSorted(6)));
        System.out.println("searchSorted(10) -> " + Arrays.toString(sorted.searchSorted(10)) + " (absent)");
        // Edge case: a 0x0 matrix is allowed and spirals to nothing.
        Matrix empty = Matrix.of(new int[0][]);
        System.out.println("0x0 matrix -> " + empty + ", spiralOrder " + empty.spiralOrder());
        try {
            a.multiply(a);
        } catch (IllegalArgumentException e) {
            System.out.println("a * a -> error: " + e.getMessage());
        }
    }
}
