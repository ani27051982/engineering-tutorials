package com.tutorials.java22.unnamedvariables;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

/**
 * Unnamed variables and patterns (JEP 456, <strong>standard in Java 22</strong>; previewed in
 * Java 21 as JEP 443): use {@code _} for a variable or pattern you have to write but never use.
 *
 * <p>Naming something you ignore is noise: readers wonder whether the name matters, and linters
 * complain that it is unused. Java 22 makes {@code _} official:
 * <ul>
 *   <li><b>unnamed variable</b> in a local declaration, {@code catch} clause, enhanced {@code for},
 *       basic {@code for}, try-with-resources, or lambda parameter;</li>
 *   <li><b>unnamed pattern</b> {@code _} inside a record pattern: matches anything (even null) and binds nothing;</li>
 *   <li><b>unnamed pattern variable</b> {@code Type _}: tests the type without binding;</li>
 *   <li>several patterns in one {@code case} label, allowed when none of them binds a name:
 *       {@code case Square _, Triangle _ ->}.</li>
 * </ul>
 * {@code _} can be declared many times in one scope and can never be read. (Since Java 9 a lone
 * {@code _} was a reserved keyword, so no existing code breaks.)
 *
 * @author Animesh Kumar Dubey
 */
public final class UnnamedVariablesExample {

    private UnnamedVariablesExample() {
    }

    /** A sale record where most code only needs some components. */
    public record Sale(String product, String region, int units, double price) {
    }

    /** Events in a small sealed hierarchy. */
    public sealed interface Event permits Click, Scroll, KeyPress {
    }

    /** A mouse click at a position. */
    public record Click(int x, int y) implements Event {
    }

    /** A scroll by some amount. */
    public record Scroll(int delta) implements Event {
    }

    /** A key press with modifiers. */
    public record KeyPress(char key, boolean ctrl) implements Event {
    }

    /**
     * Total units per product, ignoring region and price with unnamed patterns.
     *
     * @param sales the sales
     * @return units per product, sorted by product
     */
    public static Map<String, Integer> unitsPerProduct(List<Sale> sales) {
        Map<String, Integer> totals = new TreeMap<>();
        for (Sale sale : sales) {
            // Only product and units matter here; '_' says so explicitly.
            if (sale instanceof Sale(String product, _, int units, _)) {
                totals.merge(product, units, Integer::sum);
            }
        }
        return totals;
    }

    /**
     * Describes an event; uses an unnamed pattern variable and a multi-pattern case.
     *
     * @param event any event
     * @return a short description
     */
    public static String describe(Event event) {
        return switch (event) {
            case Click(var x, _) when x < 0 -> "click outside the window";
            case Click _ -> "click";                       // type test only, nothing bound
            case Scroll _, KeyPress _ -> "keyboard or wheel"; // two patterns, one branch
        };
    }

    /**
     * Counts integers in a list of strings; the exception variable is unnamed.
     *
     * @param values strings that may or may not be numbers
     * @return how many parse as int
     */
    public static int countNumbers(List<String> values) {
        int count = 0;
        for (String value : values) {
            try {
                Integer.parseInt(value);
                count++;
            } catch (NumberFormatException _) {
                // not a number: ignore it
            }
        }
        return count;
    }

    /**
     * Builds a list of {@code n} copies of a value. The basic {@code for} header declares a second,
     * unnamed variable whose initializer is called only for its side effect (the example from JEP 456).
     *
     * @param value the value
     * @param n how many
     * @param <T> type of the value
     * @return the list
     */
    public static <T> List<T> copies(T value, int n) {
        List<T> result = new ArrayList<>();
        for (int i = 0, _ = sideEffect(); i < n; i++) { // an unnamed variable in a basic for header
            result.add(value);
        }
        return result;
    }

    /** Helper for {@link #copies}: an initializer whose value is unused, only its call matters. */
    private static int sideEffect() {
        return 0;
    }

    /**
     * Joins map keys; the lambda's value parameter is unnamed.
     *
     * @param map any map
     * @return keys joined with commas, sorted
     */
    public static String keysOf(Map<String, ?> map) {
        List<String> keys = new ArrayList<>();
        new TreeMap<>(map).forEach((key, _) -> keys.add(key));
        return String.join(",", keys);
    }

    /**
     * A two-argument function that ignores its second argument.
     *
     * @return a function returning the first argument in upper case
     */
    public static BiFunction<String, Integer, String> firstOnly() {
        return (s, _) -> s.toUpperCase(Locale.ROOT);
    }

    /**
     * Lists the distinct word lengths; the per-length count from the collector is ignored with
     * an unnamed lambda parameter.
     *
     * @param words words
     * @return e.g. "lengths: 1 2 3"
     */
    public static String distinctLengths(List<String> words) {
        StringBuilder sb = new StringBuilder("lengths:");
        words.stream().collect(Collectors.groupingBy(String::length, TreeMap::new, Collectors.counting()))
                .forEach((length, _) -> sb.append(' ').append(length));
        return sb.toString();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Unnamed variables and patterns (standard in Java 22, JEP 456) ==");
        List<Sale> sales = List.of(new Sale("pen", "EU", 3, 1.0), new Sale("ink", "US", 1, 9.0),
                new Sale("pen", "US", 4, 1.2));
        out.println("unitsPerProduct = " + unitsPerProduct(sales));
        out.println("describe(Click(-1, 5)) = " + describe(new Click(-1, 5)));
        out.println("describe(Click(1, 5)) = " + describe(new Click(1, 5)));
        out.println("describe(Scroll(3)) = " + describe(new Scroll(3)));
        out.println("countNumbers([1, x, 22, 3.5]) = " + countNumbers(List.of("1", "x", "22", "3.5")));
        out.println("copies(\"ab\", 3) = " + copies("ab", 3));
        out.println("keysOf({b=1, a=2}) = " + keysOf(Map.of("b", 1, "a", 2)));
        out.println("firstOnly().apply(\"java\", 22) = " + firstOnly().apply("java", 22));
        out.println(distinctLengths(List.of("a", "bb", "cc", "ddd")));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
