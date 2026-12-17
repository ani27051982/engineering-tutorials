package behavioral.interpreter;

import java.util.Map;

/**
 * Integer division truncated toward zero ({@code -7 / 2 == -3}), which is what Java's {@code /}
 * already does. Both operands are always evaluated, left first.
 *
 * @param left dividend
 * @param right divisor
 *
 * @author Animesh Kumar Dubey
 */
public record Divide(Expression left, Expression right) implements Expression {

    @Override
    public long evaluate(Map<String, Long> context) {
        long dividend = left.evaluate(context);
        long divisor = right.evaluate(context);
        if (divisor == 0) {
            throw new DivisionByZeroException("division by zero in " + this);
        }
        if (dividend == Long.MIN_VALUE && divisor == -1) {
            throw new ArithmeticException("long overflow"); // the one division that overflows
        }
        return dividend / divisor;
    }

    @Override
    public String toString() {
        return "(" + left + " / " + right + ")";
    }
}
