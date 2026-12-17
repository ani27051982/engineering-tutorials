package behavioral.interpreter;

import java.util.Map;

/**
 * Convenience entry point: parse and evaluate in one call.
 *
 * @author Animesh Kumar Dubey
 */
public final class Interpreter {

    private Interpreter() {
    }

    /**
     * Parses and evaluates {@code source}. When the same rule is evaluated often, parse it once with
     * {@link Parser#parse(String)} and keep the tree.
     *
     * @param source expression text
     * @param context variable values by name
     * @return the value
     * @throws ExpressionException for any syntax or evaluation error
     */
    public static long evaluate(String source, Map<String, Long> context) {
        return Parser.parse(source).evaluate(context);
    }
}
