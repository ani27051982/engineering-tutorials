package com.tutorials.java8.functionalinterfaces;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;

/**
 * The {@code java.util.function} package (JEP 109, Standard in Java 8): 43 ready-made functional
 * interfaces so that APIs (streams, Optional, Map.computeIfAbsent...) and your own code share one
 * vocabulary instead of everybody inventing {@code Transformer}, {@code Filter}, {@code Callback}.
 *
 * <p>The four shapes to remember:
 * <ul>
 *   <li>{@link Function}{@code <T,R>}: T in, R out ({@code apply})</li>
 *   <li>{@link Predicate}{@code <T>}: T in, boolean out ({@code test})</li>
 *   <li>{@link Supplier}{@code <T>}: nothing in, T out ({@code get})</li>
 *   <li>{@link Consumer}{@code <T>}: T in, nothing out ({@code accept})</li>
 * </ul>
 * plus two-argument versions ({@code BiFunction}, {@code BiPredicate}, {@code BiConsumer}),
 * same-type versions ({@code UnaryOperator}, {@code BinaryOperator}) and primitive versions
 * ({@code IntPredicate}, {@code ToIntFunction}, {@code IntBinaryOperator}...) that avoid boxing.
 *
 * <p>The interfaces also carry <em>default methods</em> that combine functions:
 * {@code andThen}, {@code compose}, {@code and}, {@code or}, {@code negate}. That is how you
 * build behaviour out of small pieces.
 *
 * @author Animesh Kumar Dubey
 */
public final class FunctionalInterfacesExample {

    private FunctionalInterfacesExample() {
    }

    /**
     * A custom functional interface. {@link FunctionalInterface} is optional, but it makes the
     * compiler reject a second abstract method, so the interface cannot accidentally stop
     * being usable as a lambda target.
     */
    @FunctionalInterface
    public interface PriceRule {
        /**
         * Applies the rule to a price in cents.
         *
         * @param cents the input price in cents
         * @return the adjusted price in cents
         */
        long apply(long cents);

        /**
         * Default methods do not count as abstract, so the interface stays functional.
         *
         * @param next the rule to run after this one
         * @return a rule that runs this rule, then {@code next}
         */
        default PriceRule then(PriceRule next) {
            return cents -> next.apply(apply(cents));
        }
    }

    /**
     * Shows {@code Function.andThen} versus {@code Function.compose}: the order differs.
     *
     * @param x the input
     * @return "andThen=..., compose=..."
     */
    public static String andThenVersusCompose(int x) {
        Function<Integer, Integer> plusOne = n -> n + 1;
        Function<Integer, Integer> timesTwo = n -> n * 2;
        // plusOne.andThen(timesTwo): first +1, then *2  ->  (x + 1) * 2
        int andThen = plusOne.andThen(timesTwo).apply(x);
        // plusOne.compose(timesTwo): first *2, then +1  ->  x * 2 + 1
        int compose = plusOne.compose(timesTwo).apply(x);
        return "andThen=" + andThen + ", compose=" + compose;
    }

    /**
     * Builds a predicate from smaller ones with {@code and}, {@code or} and {@code negate}.
     *
     * @return a predicate: non-empty AND (starts with "J" OR ends with "a") AND NOT "Jakarta"
     */
    public static Predicate<String> javaishName() {
        Predicate<String> nonEmpty = s -> !s.isEmpty();
        Predicate<String> startsWithJ = s -> s.startsWith("J");
        Predicate<String> endsWithA = s -> s.endsWith("a");
        // Predicate.isEqual is a static factory that is null-safe (uses Objects.equals).
        Predicate<String> isJakarta = Predicate.isEqual("Jakarta");
        return nonEmpty.and(startsWithJ.or(endsWithA)).and(isJakarta.negate());
    }

    /**
     * Filters with the predicate from {@link #javaishName()}.
     *
     * @param names the candidates
     * @return the names that match, in input order
     */
    public static List<String> filterJavaish(List<String> names) {
        List<String> result = new ArrayList<>();
        Predicate<String> p = javaishName();
        for (String n : names) {
            if (p.test(n)) {
                result.add(n);
            }
        }
        return result;
    }

    /**
     * Uses Consumer.andThen to run two side effects in order.
     *
     * @param value the value to record
     * @return the log lines produced by the chained consumers
     */
    public static List<String> chainedConsumers(String value) {
        List<String> log = new ArrayList<>();
        Consumer<String> audit = v -> log.add("audit:" + v);
        Consumer<String> store = v -> log.add("store:" + v);
        audit.andThen(store).accept(value);
        return log;
    }

    /**
     * Shows a lazily evaluated default: the Supplier only runs when actually needed.
     *
     * @param configured the configured value, may be null
     * @param fallback computes the default; only called when {@code configured} is null
     * @return the configured value or the computed fallback
     */
    public static String valueOrCompute(String configured, Supplier<String> fallback) {
        return configured != null ? configured : fallback.get();
    }

    /**
     * Shows the two-argument and same-type variants, and BinaryOperator.minBy.
     *
     * @return a short description of each result
     */
    public static String biAndOperatorVariants() {
        BiFunction<String, Integer, String> repeat = (s, n) -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                sb.append(s);
            }
            return sb.toString();
        };
        UnaryOperator<String> upper = String::toUpperCase;
        // minBy turns a Comparator into a BinaryOperator that keeps the smaller argument.
        BinaryOperator<String> shorter = BinaryOperator.minBy(Comparator.comparingInt(String::length));
        return "repeat=" + repeat.apply("ab", 3)
                + ", upper=" + upper.apply("java")
                + ", shorter=" + shorter.apply("lambda", "fn")
                + ", identity=" + Function.<String>identity().apply("same");
    }

    /**
     * Uses primitive specialisations, which avoid boxing every int into an Integer.
     *
     * @param values the numbers
     * @return the sum of the even values, computed with IntPredicate and IntBinaryOperator
     */
    public static int sumOfEvens(int[] values) {
        IntPredicate even = v -> v % 2 == 0;
        IntBinaryOperator plus = (a, b) -> a + b;
        int sum = 0;
        for (int v : values) {
            if (even.test(v)) {
                sum = plus.applyAsInt(sum, v);
            }
        }
        return sum;
    }

    /**
     * Applies a {@link ToIntFunction} to every element (e.g. String::length).
     *
     * @param words the words
     * @param metric how to turn a word into an int
     * @return the total of the metric over all words
     */
    public static int total(List<String> words, ToIntFunction<String> metric) {
        int total = 0;
        for (String w : words) {
            total += metric.applyAsInt(w);
        }
        return total;
    }

    /**
     * Chains two custom {@link PriceRule}s using the interface's default method.
     *
     * @param cents the input price in cents
     * @return price after a 10% discount followed by adding 250 cents shipping
     */
    public static long discountThenShipping(long cents) {
        PriceRule tenPercentOff = c -> c - c / 10;
        PriceRule shipping = c -> c + 250;
        return tenPercentOff.then(shipping).apply(cents);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== java.util.function (JEP 109, Standard in Java 8) ==");
        out.println("x=5: " + andThenVersusCompose(5));
        out.println("javaish names: "
                + filterJavaish(Arrays.asList("Java", "Kotlin", "Scala", "Jakarta", "", "Jython")));
        out.println("chained consumers: " + chainedConsumers("order-42"));
        out.println("valueOrCompute(\"set\")  = " + valueOrCompute("set", () -> "computed"));
        out.println("valueOrCompute(null)   = " + valueOrCompute(null, () -> "computed"));
        out.println(biAndOperatorVariants());
        out.println("sum of evens in 1..10: " + sumOfEvens(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10}));
        out.println("total length: " + total(Arrays.asList("a", "bb", "ccc"), String::length));
        out.println("custom PriceRule 10000c -> " + discountThenShipping(10_000) + "c");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
