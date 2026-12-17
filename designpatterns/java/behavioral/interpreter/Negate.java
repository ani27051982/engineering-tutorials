package behavioral.interpreter;

import java.util.Map;

/**
 * Unary minus.
 *
 * @param operand the negated expression
 *
 * @author Animesh Kumar Dubey
 */
public record Negate(Expression operand) implements Expression {

    @Override
    public long evaluate(Map<String, Long> context) {
        return Math.negateExact(operand.evaluate(context));
    }

    @Override
    public String toString() {
        return "(-" + operand + ")";
    }
}
