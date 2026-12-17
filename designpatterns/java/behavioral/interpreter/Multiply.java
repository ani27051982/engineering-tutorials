package behavioral.interpreter;

import java.util.Map;

/**
 * Multiplication. Both operands are always evaluated, left first.
 *
 * @param left left operand
 * @param right right operand
 *
 * @author Animesh Kumar Dubey
 */
public record Multiply(Expression left, Expression right) implements Expression {

    @Override
    public long evaluate(Map<String, Long> context) {
        return Math.multiplyExact(left.evaluate(context), right.evaluate(context));
    }

    @Override
    public String toString() {
        return "(" + left + " * " + right + ")";
    }
}
