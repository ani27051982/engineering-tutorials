package behavioral.interpreter;

import java.util.Map;

/**
 * A name looked up in the context at evaluation time.
 *
 * @param name the variable name (case sensitive)
 *
 * @author Animesh Kumar Dubey
 */
public record Variable(String name) implements Expression {

    @Override
    public long evaluate(Map<String, Long> context) {
        Long value = context.get(name);
        if (value == null) {
            throw new UnknownVariableException("unknown variable: " + name);
        }
        return value;
    }

    @Override
    public String toString() {
        return name;
    }
}
