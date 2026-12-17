package com.tutorials.java8.typeinference;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * Generalized target-type inference (JEP 101, Standard in Java 8).
 *
 * <p>Java 7 inferred a generic method's type arguments only from its own arguments, or from an
 * assignment. In a method-call argument position it gave up and picked {@code Object}, so
 * {@code printNames(Collections.emptyList())} failed to compile and you had to write
 * {@code Collections.<String>emptyList()}. Java 8 also uses the <em>target type</em> (the
 * parameter type of the enclosing call) and infers through chains of nested generic calls. This
 * is what makes lambdas and the Stream API usable at all.
 *
 * <p>Limit to know: inference flows into method arguments, but not backwards through a chained
 * call's receiver. {@code Comparator.comparing(p -> p.length()).reversed()} does not compile,
 * because the lambda's type is needed before {@code reversed()} knows the target; give the
 * parameter a type or use a method reference.
 *
 * @author Animesh Kumar Dubey
 */
public final class TargetTypeInferenceExample {

    private TargetTypeInferenceExample() {
    }

    /**
     * A method expecting a {@code List<String>}.
     *
     * @param names the names
     * @return how many names there are
     */
    public static int countNames(List<String> names) {
        return names.size();
    }

    /**
     * In Java 7 this needed {@code Collections.<String>emptyList()}; Java 8 infers String from
     * the parameter type of {@link #countNames}.
     *
     * @return 0
     */
    public static int emptyListAsArgument() {
        return countNames(Collections.emptyList());
    }

    /**
     * A generic helper whose type argument is inferred from the surrounding call.
     *
     * @param <T> element type
     * @param first the first element
     * @return a mutable list holding the element
     */
    public static <T> List<T> listOf(T first) {
        List<T> list = new ArrayList<>();
        list.add(first);
        return list;
    }

    /**
     * Nested generic calls: the inner call's type comes from the outer call's parameter.
     *
     * @return the size of a list of lists built with nested inferred calls
     */
    public static int nestedInference() {
        List<List<String>> nested = listOf(listOf("x"));
        return nested.size() + nested.get(0).size();
    }

    /**
     * Lambda parameter types also come from the target: here {@code Function<String, Integer>}.
     *
     * @param f a function to apply
     * @param input the input
     * @return the result
     */
    public static Integer apply(Function<String, Integer> f, String input) {
        return f.apply(input);
    }

    /**
     * The limit: for a chained {@code reversed()} the lambda parameter needs an explicit type.
     *
     * @param words words to sort
     * @return words sorted by length, longest first
     */
    public static List<String> longestFirst(List<String> words) {
        List<String> copy = new ArrayList<>(words);
        // Comparator.comparing(w -> w.length()).reversed() would NOT compile: w would be Object.
        copy.sort(Comparator.comparing((String w) -> w.length()).reversed());
        return copy;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Generalized target-type inference (JEP 101, Standard in Java 8) ==");
        out.println("countNames(Collections.emptyList()) = " + emptyListAsArgument());
        out.println("nested listOf(listOf(\"x\")) sizes added = " + nestedInference());
        out.println("lambda typed from target: apply(s -> s.length(), \"inference\") = " + apply(s -> s.length(), "inference"));
        out.println("explicit lambda type before reversed(): " + longestFirst(java.util.Arrays.asList("aa", "a", "aaa")));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
