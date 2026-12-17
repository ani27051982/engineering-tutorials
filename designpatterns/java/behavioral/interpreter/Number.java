package behavioral.interpreter;

import java.util.Map;

/**
 * An integer literal. (The name shadows {@code java.lang.Number} inside this package only.)
 *
 * @param value the literal value
 *
 * @author Animesh Kumar Dubey
 */
public record Number(long value) implements Expression {

    @Override
    public long evaluate(Map<String, Long> context) {
        return value;
    }

    @Override
    public String toString() {
        return Long.toString(value);
    }
}
