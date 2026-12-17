package com.tutorials.java8.lambdas;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Lambda expressions (JEP 126, Standard in Java 8): a compact way to write an implementation of
 * a functional interface (an interface with exactly one abstract method).
 *
 * <p>Before Java 8 the only way to pass behaviour around was an anonymous inner class, which
 * needed five lines of ceremony for one line of logic. A lambda is just
 * {@code (parameters) -> body}. The compiler works out which interface it implements from the
 * <em>target type</em>: the type of the variable, parameter or return value it is assigned to.
 * The same lambda text can therefore be a {@code Comparator} in one place and a
 * {@code BinaryOperator} in another.
 *
 * <p>Two behaviours differ from anonymous classes and are shown below: {@code this} inside a
 * lambda means the enclosing object (a lambda does not introduce a new scope), and a lambda can
 * only read local variables that are final or effectively final (see
 * {@link EffectivelyFinalExample}).
 *
 * @author Animesh Kumar Dubey
 */
public final class LambdaExample {

    /** Name used by {@link #describeThis()} to show what {@code this} means inside a lambda. */
    private final String name = "LambdaExample-instance";

    private LambdaExample() {
    }

    /**
     * Sorts names by length the old way, with an anonymous inner class.
     *
     * @param names the names to sort (not modified)
     * @return a new list sorted by length, shortest first
     */
    public static List<String> sortByLengthAnonymousClass(List<String> names) {
        List<String> copy = new ArrayList<>(names);
        // Pre-Java 8: a whole class body just to say "compare by length".
        Collections.sort(copy, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Integer.compare(a.length(), b.length());
            }
        });
        return copy;
    }

    /**
     * Sorts names by length with a lambda; behaves exactly like {@link #sortByLengthAnonymousClass}.
     *
     * @param names the names to sort (not modified)
     * @return a new list sorted by length, shortest first
     */
    public static List<String> sortByLengthLambda(List<String> names) {
        List<String> copy = new ArrayList<>(names);
        // The target type is Comparator<String>, so (a, b) are Strings and the body must return int.
        // Collections.sort is stable, so names of equal length keep their original order.
        copy.sort((a, b) -> Integer.compare(a.length(), b.length()));
        return copy;
    }

    /**
     * Shows every syntactic form a lambda can take. Each entry is applied to show it is real code.
     *
     * @return one line per form, "form => result"
     */
    public static List<String> syntaxForms() {
        List<String> lines = new ArrayList<>();

        // 1. No parameters: empty parentheses are required.
        Supplier<String> noArgs = () -> "hello";
        lines.add("() -> \"hello\"                    => " + noArgs.get());

        // 2. One parameter: the parentheses around it are optional and the type is inferred.
        Function<Integer, Integer> oneArg = x -> x * 2;
        lines.add("x -> x * 2                       => " + oneArg.apply(21));

        // 3. Several parameters: parentheses required; types inferred from BinaryOperator<Integer>.
        BinaryOperator<Integer> twoArgs = (a, b) -> a + b;
        lines.add("(a, b) -> a + b                  => " + twoArgs.apply(2, 3));

        // 4. Explicit parameter types: allowed, but then every parameter must be typed.
        BinaryOperator<Integer> typed = (Integer a, Integer b) -> a * b;
        lines.add("(Integer a, Integer b) -> a * b  => " + typed.apply(4, 5));

        // 5. Block body: braces, statements and an explicit return.
        Function<String, String> block = s -> {
            String trimmed = s.trim();
            return trimmed.toUpperCase();
        };
        lines.add("s -> { ...; return ...; }        => " + block.apply("  shout  "));
        return lines;
    }

    /**
     * Shows that the same lambda text gets different types from different targets.
     *
     * @return the results of using {@code () -> "done"} as a Supplier and as a Callable
     * @throws Exception never in practice; Callable.call declares it
     */
    public static String sameLambdaDifferentTargets() throws Exception {
        // Identical source text, two unrelated interfaces: the target type decides.
        Supplier<String> asSupplier = () -> "done";
        Callable<String> asCallable = () -> "done";
        return asSupplier.get() + "/" + asCallable.call();
    }

    /**
     * Shows that {@code this} inside a lambda is the enclosing instance, while {@code this}
     * inside an anonymous class is the anonymous object itself.
     *
     * @return the two descriptions, lambda first
     */
    public static String[] describeThis() {
        return new LambdaExample().thisInsideLambdaAndAnonymousClass();
    }

    /** Instance helper for {@link #describeThis()}; needs an instance so {@code this} exists. */
    private String[] thisInsideLambdaAndAnonymousClass() {
        // In the lambda, "this" is the LambdaExample instance, so this.name is our field.
        Supplier<String> lambda = () -> this.name;
        // In the anonymous class, "this" is the Supplier object; it has no "name" field,
        // so we print its class kind instead (anonymous classes are named Outer$1, Outer$2...).
        Supplier<String> anonymous = new Supplier<String>() {
            @Override
            public String get() {
                return this.getClass().isAnonymousClass() ? "anonymous Supplier object" : "?";
            }
        };
        return new String[] {lambda.get(), anonymous.get()};
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Lambda expressions (JEP 126, Standard in Java 8) ==");
        List<String> names = Arrays.asList("Charlotte", "Bo", "Ann", "Dmitri");
        out.println("anonymous class sort: " + sortByLengthAnonymousClass(names));
        out.println("lambda sort:          " + sortByLengthLambda(names));
        out.println("-- syntax forms --");
        for (String line : syntaxForms()) {
            out.println(line);
        }
        try {
            out.println("same lambda as Supplier and Callable: " + sameLambdaDifferentTargets());
        } catch (Exception e) {
            out.println("unexpected: " + e);
        }
        String[] thisValues = describeThis();
        out.println("'this' in a lambda:          " + thisValues[0]);
        out.println("'this' in an anonymous class: " + thisValues[1]);
    }

    /** Runs the demo on the console: {@code java -cp target/classes com.tutorials.java8.lambdas.LambdaExample}. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
