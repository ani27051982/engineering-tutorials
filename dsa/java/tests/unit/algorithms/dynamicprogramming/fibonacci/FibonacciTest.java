package unit.algorithms.dynamicprogramming.fibonacci;

import algorithms.dynamicprogramming.fibonacci.Fibonacci;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link Fibonacci}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FibonacciTest {

    @Test
    void fibonacciSmallValues() {
        long[] expected = {0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55};
        for (int n = 0; n < expected.length; n++) {
            assertEquals(expected[n], Fibonacci.fibonacciMemo(n));
            assertEquals(expected[n], Fibonacci.fibonacciBottomUp(n));
        }
    }

    @Test
    @DisplayName("memoised and bottom-up Fibonacci agree up to the long limit")
    void fibonacciVariantsAgree() {
        for (int n = 0; n <= Fibonacci.MAX_FIBONACCI_N; n++) {
            assertEquals(Fibonacci.fibonacciBottomUp(n), Fibonacci.fibonacciMemo(n));
        }
        assertEquals(7_540_113_804_746_346_429L, Fibonacci.fibonacciBottomUp(92));
    }

    @Test
    void fibonacciRejectsOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> Fibonacci.fibonacciMemo(-1));
        assertThrows(IllegalArgumentException.class, () -> Fibonacci.fibonacciBottomUp(93));
    }
}
