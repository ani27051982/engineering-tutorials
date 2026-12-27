package com.tutorials.java8.methodreferences;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Method and constructor references (JEP 126, Standard in Java 8): {@code Type::method}, a
 * shorthand for a lambda that only calls one existing method.
 *
 * <p>There are four kinds, each with the lambda it replaces:
 * <table border="1">
 *   <caption>The four kinds of method reference</caption>
 *   <tr><th>Kind</th><th>Reference</th><th>Equivalent lambda</th></tr>
 *   <tr><td>static method</td><td>{@code Integer::parseInt}</td><td>{@code s -> Integer.parseInt(s)}</td></tr>
 *   <tr><td>bound instance (a specific object)</td><td>{@code prefix::concat}</td><td>{@code s -> prefix.concat(s)}</td></tr>
 *   <tr><td>unbound instance (first argument is the receiver)</td><td>{@code String::toUpperCase}</td><td>{@code s -> s.toUpperCase()}</td></tr>
 *   <tr><td>constructor</td><td>{@code ArrayList::new}</td><td>{@code () -> new ArrayList<>()}</td></tr>
 * </table>
 *
 * <p>Use a method reference when it reads better than the lambda; keep the lambda when the
 * reference would hide what happens (for example when arguments are reordered).
 *
 * @author Animesh Kumar Dubey
 */
public final class MethodReferencesExample {

    private MethodReferencesExample() {
    }

    /** Small value type with a two-argument constructor, used to show {@code Point::new}. */
    public static final class Point {
        private final int x;
        private final int y;

        /**
         * Creates a point.
         *
         * @param x the x coordinate
         * @param y the y coordinate
         */
        public Point(int x, int y) {
            this.x = x;
            this.y = y;
        }

        @Override
        public String toString() {
            return "(" + x + "," + y + ")";
        }
    }

    /**
     * Static method reference: {@code Integer::parseInt}.
     *
     * @param texts numbers as text
     * @return the parsed numbers
     */
    public static List<Integer> parseAll(List<String> texts) {
        return texts.stream().map(Integer::parseInt).collect(Collectors.toList());
    }

    /**
     * Bound instance method reference: the receiver {@code prefix} is fixed when the reference
     * is created.
     *
     * @param prefix the text to put in front
     * @param words the words to prefix
     * @return each word with the prefix in front
     */
    public static List<String> prefixAll(String prefix, List<String> words) {
        // prefix::concat  ==  w -> prefix.concat(w)
        return words.stream().map(prefix::concat).collect(Collectors.toList());
    }

    /**
     * Unbound instance method reference: the first lambda argument becomes the receiver.
     *
     * @param words the words to upper-case
     * @return upper-cased words
     */
    public static List<String> upperAll(List<String> words) {
        // String::toUpperCase  ==  w -> w.toUpperCase(), which uses the JVM's default locale: under a
        // Turkish one "filter" becomes "F\u0130LTER". A fixed locale needs the lambda: w -> w.toUpperCase(Locale.ROOT).
        return words.stream().map(String::toUpperCase).collect(Collectors.toList());
    }

    /**
     * Unbound reference with two arguments: {@code String::compareToIgnoreCase} becomes a
     * {@code BiFunction} whose first argument is the receiver.
     *
     * @param a the receiver
     * @param b the argument
     * @return {@code a.compareToIgnoreCase(b)}
     */
    public static int compareIgnoringCase(String a, String b) {
        BiFunction<String, String, Integer> cmp = String::compareToIgnoreCase;
        return cmp.apply(a, b);
    }

    /**
     * Constructor references: no-arg ({@code TreeSet::new}), with arguments ({@code Point::new})
     * and array constructor ({@code String[]::new}).
     *
     * @return a description of the three objects created through constructor references
     */
    public static String constructorReferences() {
        Supplier<TreeSet<String>> setFactory = TreeSet::new;
        TreeSet<String> set = setFactory.get();
        set.addAll(Arrays.asList("b", "a", "c"));

        BiFunction<Integer, Integer, Point> pointFactory = Point::new;
        Point p = pointFactory.apply(3, 4);

        // Array constructor reference: an IntFunction that creates an array of the given size.
        IntFunction<String[]> arrayFactory = String[]::new;
        String[] array = arrayFactory.apply(3);

        return "set=" + set + ", point=" + p + ", array length=" + array.length;
    }

    /**
     * Typical real use: {@code toArray(String[]::new)} gives a correctly typed array.
     *
     * @param words the words
     * @return the words as a String[]
     */
    public static String[] toTypedArray(List<String> words) {
        return words.stream().toArray(String[]::new);
    }

    /**
     * Shows a reference to an instance method of {@code this}-like object and to a
     * method on a function itself ({@code Function::apply} style composition).
     *
     * @param words the words
     * @return lengths of the words, computed through a stored Function
     */
    public static List<Integer> lengthsVia(List<String> words) {
        Function<String, Integer> length = String::length;
        List<Integer> out = new ArrayList<>();
        // length::apply is a bound reference to the Function object's own method.
        words.stream().map(length::apply).forEach(out::add); // out::add is bound as well
        return out;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Method and constructor references (JEP 126, Standard in Java 8) ==");
        out.println("static     Integer::parseInt      -> " + parseAll(Arrays.asList("1", "22", "333")));
        out.println("bound      \"pre-\"::concat         -> " + prefixAll("pre-", Arrays.asList("view", "fix")));
        out.println("unbound    String::toUpperCase    -> " + upperAll(Arrays.asList("map", "reduce")));
        out.println("unbound 2-arg compareToIgnoreCase(\"JAVA\",\"java\") -> " + compareIgnoringCase("JAVA", "java"));
        out.println("constructors -> " + constructorReferences());
        out.println("toArray(String[]::new) -> " + Arrays.toString(toTypedArray(Arrays.asList("x", "y"))));
        out.println("length::apply and out::add -> " + lengthsVia(Arrays.asList("one", "three")));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
