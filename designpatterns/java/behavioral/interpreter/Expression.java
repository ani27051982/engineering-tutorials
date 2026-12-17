package behavioral.interpreter;

import java.util.Map;

/**
 * A node of the expression tree. Each grammar rule is one implementation, and each one knows how to
 * evaluate itself: a {@link Multiply} evaluates its two children and multiplies the results.
 * The interface is sealed, so the full list of node types is visible here.
 *
 * <p>{@link #toString()} returns the canonical, fully parenthesised text; parsing it again gives an
 * equal tree.
 *
 * @author Animesh Kumar Dubey
 */
public sealed interface Expression permits Number, Variable, Negate, Add, Subtract, Multiply, Divide {

    /**
     * Computes the value. Arithmetic is exact 64-bit: an overflow throws {@link ArithmeticException}
     * instead of wrapping around silently.
     *
     * @param context variable values by name
     * @return the value
     * @throws UnknownVariableException if a variable is missing from the context
     * @throws DivisionByZeroException if a divisor evaluates to 0
     */
    long evaluate(Map<String, Long> context);

    /**
     * The canonical text: digits, names, {@code (-x)} and {@code (left op right)}.
     *
     * @return the canonical text
     */
    @Override
    String toString();
}
