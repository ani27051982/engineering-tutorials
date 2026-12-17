package behavioral.interpreter;

import java.util.Map;

/**
 * Addition. Both operands are always evaluated, left first.
 *
 * @param left left operand
 * @param right right operand
 *
 * @author Animesh Kumar Dubey
 */
public record Add(Expression left, Expression right) implements Expression {

    @Override
    public long evaluate(Map<String, Long> context) {
        return Math.addExact(left.evaluate(context), right.evaluate(context));
    }

    @Override
    public String toString() {
        return "(" + left + " + " + right + ")";
    }
}
