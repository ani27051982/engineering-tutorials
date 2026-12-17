package com.tutorials.java11.lambdavar;

import java.io.PrintStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * {@code var} in lambda parameters (JEP 323, standard in Java 11).
 *
 * <p>Java 10 introduced {@code var} for local variables. Java 11 lets the same keyword appear
 * in the parameter list of an implicitly typed lambda: {@code (var a, var b) -> a + b}. The types
 * are still inferred exactly as for {@code (a, b) -> a + b}; nothing changes at run time.
 *
 * <p>Why bother, then? Because a bare inferred parameter cannot carry an annotation or the
 * {@code final} modifier, while a {@code var} parameter can:
 * {@code (@NonNull var s) -> ...} or {@code (final var s) -> ...}. Before Java 11 the only way
 * to annotate a lambda parameter was to write its full type, which can be long.
 *
 * <p>Rules (checked by the compiler, see the unit tests that compile bad snippets):
 * <ul>
 *   <li>All or nothing: {@code (var a, b)} and {@code (var a, String b)} do not compile.</li>
 *   <li>A single {@code var} parameter still needs parentheses: {@code var s -> ...} is an error.</li>
 * </ul>
 *
 * <p>Status: Standard (JEP 323).
 *
 * @author Animesh Kumar Dubey
 */
public final class LambdaVarExample {

    private LambdaVarExample() {
    }

    /**
     * Example annotation for lambda parameters: documents that the value must not be null.
     *
     * <p>It is a plain declaration annotation on parameters; frameworks and checkers (e.g. a
     * nullness checker) read such annotations at compile time.
     *
     * @author Animesh Kumar Dubey
     */
    @Retention(RetentionPolicy.CLASS)
    @Target(ElementType.PARAMETER)
    public @interface NotNull {
    }

    /** {@code (var a, var b)}: identical to {@code (a, b)}, both inferred as Integer here. */
    public static int add(int x, int y) {
        BiFunction<Integer, Integer, Integer> sum = (var a, var b) -> a + b;
        return sum.apply(x, y);
    }

    /**
     * The real reason for the feature: an annotation (and {@code final}) on an inferred parameter.
     *
     * <p>The parameter {@code word} is a String (inferred), annotated, and cannot be reassigned.
     */
    public static List<String> shout(List<String> words) {
        Function<String, String> upper = (@NotNull final var word) -> {
            // word = "x";  <- would not compile: the parameter is final
            if (word == null) {
                throw new IllegalArgumentException("null word in " + words);
            }
            return word.toUpperCase(Locale.ROOT) + "!";
        };
        return words.stream().map(upper).collect(Collectors.toList());
    }

    /** {@code var} also works in lambdas passed straight to a stream operation. */
    public static String joinLengths(List<String> words) {
        return words.stream()
                .map((var w) -> w + "=" + w.length())
                .collect(Collectors.joining(", "));
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11, JEP 323] var in lambda parameters");
        out.println("(var a, var b) -> a + b applied to 2, 3 = " + add(2, 3));
        out.println("(@NotNull final var word) -> ... on [java, eleven] = " + shout(List.of("java", "eleven")));
        out.println("map((var w) -> w + \"=\" + w.length()) = " + joinLengths(List.of("var", "lambda")));
        out.println("Not allowed: (var a, b), (var a, String b), var s -> s (parentheses required)");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
