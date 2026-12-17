package integration;

import algorithms.divideandconquer.strassen.Strassen;
import algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Strassen agrees with the naive triple loop on seeded random matrices of many shapes
 * (including sizes that need padding), and a chain of products evaluated in the order chosen by
 * matrix-chain multiplication gives the same matrix as left-to-right evaluation.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsMoreStrassenNaiveTest {

    private static long[][] random(Random random, int rows, int cols) {
        long[][] m = new long[rows][cols];
        for (long[] row : m) {
            for (int j = 0; j < cols; j++) {
                row[j] = random.nextInt(41) - 20;
            }
        }
        return m;
    }

    /** Textbook triple loop, written here independently of the lesson code. */
    private static long[][] naive(long[][] a, long[][] b) {
        long[][] c = new long[a.length][b[0].length];
        for (int i = 0; i < a.length; i++) {
            for (int j = 0; j < b[0].length; j++) {
                for (int k = 0; k < b.length; k++) {
                    c[i][j] += a[i][k] * b[k][j];
                }
            }
        }
        return c;
    }

    @Test
    void strassenAgreesWithNaiveMultiplication() {
        Random random = new Random(77);
        for (int round = 0; round < 60; round++) {
            int r = 1 + random.nextInt(17);
            int inner = 1 + random.nextInt(17);
            int c = 1 + random.nextInt(17);
            long[][] a = random(random, r, inner);
            long[][] b = random(random, inner, c);
            assertArrayEquals(naive(a, b), Strassen.strassen(a, b), r + "x" + inner + " * " + inner + "x" + c);
        }
    }

    @Test
    void chainInTheOptimalOrderEqualsLeftToRight() {
        Random random = new Random(8);
        for (int round = 0; round < 20; round++) {
            int count = 1 + random.nextInt(5);
            int[] dims = random.ints(count + 1, 1, 7).toArray();
            long[][][] matrices = new long[count][][];
            for (int i = 0; i < count; i++) {
                matrices[i] = random(random, dims[i], dims[i + 1]);
            }
            long[][] leftToRight = matrices[0];
            for (int i = 1; i < count; i++) {
                leftToRight = naive(leftToRight, matrices[i]);
            }
            String order = MatrixChainMultiplication.matrixChain(dims).parenthesization();
            int[] position = {0};
            assertArrayEquals(leftToRight, evaluate(order, position, matrices), order);
            assertEquals(order.length(), position[0]);
        }
    }

    /** Evaluates a parenthesisation such as "((A1A2)A3)" with Strassen products. */
    private static long[][] evaluate(String order, int[] position, long[][][] matrices) {
        if (order.charAt(position[0]) == 'A') {
            int start = ++position[0];
            while (position[0] < order.length() && Character.isDigit(order.charAt(position[0]))) {
                position[0]++;
            }
            return matrices[Integer.parseInt(order.substring(start, position[0])) - 1];
        }
        position[0]++; // '('
        long[][] left = evaluate(order, position, matrices);
        long[][] right = evaluate(order, position, matrices);
        position[0]++; // ')'
        return Strassen.strassen(left, right);
    }
}
