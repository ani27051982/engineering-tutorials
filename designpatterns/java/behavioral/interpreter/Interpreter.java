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

    /**
     * Runnable demo of the Interpreter lesson: a pricing rule is tokenized, parsed once into an
     * expression tree, printed in canonical form and evaluated against several contexts. Shows
     * precedence and left-associativity, plus a syntax error, an unknown variable and division by
     * zero.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.interpreter.Interpreter}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Interpreter ==");
        String source = "price * qty - qty / 10 * price";
        System.out.println("tokenize(\"" + source + "\") -> " + Tokenizer.tokenize(source).size() + " tokens, first "
                + Tokenizer.tokenize(source).get(0));
        // Parse once, evaluate many times: the tree is the reusable "sentence" of the little language.
        Expression rule = Parser.parse(source);
        System.out.println("parse -> " + rule);
        System.out.println("evaluate {price=1000, qty=25} -> " + rule.evaluate(Map.of("price", 1000L, "qty", 25L)));
        System.out.println("evaluate {price=1000, qty=9} -> " + rule.evaluate(Map.of("price", 1000L, "qty", 9L)));
        System.out.println("evaluate(\"10 - 4 - 3\") -> " + evaluate("10 - 4 - 3", Map.of()) + " (left-associative)");
        System.out.println("evaluate(\"-(2 + 3) * 4\") -> " + evaluate("-(2 + 3) * 4", Map.of()));
        System.out.println("evaluate(\"7 / 2\") -> " + evaluate("7 / 2", Map.of()) + " (integer division)");
        for (String bad : new String[] {"2 +", "price * tax", "1 / (qty - qty)"}) {
            try {
                evaluate(bad, Map.of("price", 1000L, "qty", 3L));
            } catch (ExpressionException e) {
                System.out.println("evaluate(\"" + bad + "\") -> error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
    }
}
