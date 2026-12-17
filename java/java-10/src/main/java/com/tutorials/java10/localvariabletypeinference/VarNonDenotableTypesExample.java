package com.tutorials.java10.localvariabletypeinference;

import java.io.PrintStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * {@code var} with types you cannot write down (JEP 286, Standard in Java 10): anonymous classes,
 * intersection types and captured wildcards.
 *
 * <p>Some expressions have a type that has no name in Java source ("non-denotable"):
 * <ul>
 *   <li>an anonymous class: its members exist, but there is no name to declare a variable with;</li>
 *   <li>an intersection such as {@code Comparable<?> & Serializable}, produced by generic
 *       inference (for example a conditional expression mixing two types);</li>
 *   <li>a capture of a wildcard ({@code capture of ?}).</li>
 * </ul>
 * Before Java 10 you had to widen such a value to a supertype you could write (and lose its
 * extra members). With {@code var}, the variable gets the full inferred type, so the extra
 * members stay usable inside the method. This is an advanced trick: use it for small local
 * helpers, not as a substitute for a real named class.
 *
 * @author Animesh Kumar Dubey
 */
public final class VarNonDenotableTypesExample {

    private VarNonDenotableTypesExample() {
    }

    /**
     * An ad-hoc tuple: an anonymous class with fields, readable through a var variable.
     *
     * @param words words to summarise
     * @return "shortest/longest" computed through the anonymous object's fields
     */
    public static String adHocTuple(List<String> words) {
        var stats = new Object() {       // type: an anonymous subclass of Object
            String shortest = null;      // these fields are visible through 'stats'...
            String longest = null;       // ...because var keeps the anonymous type
        };
        for (var w : words) {
            if (stats.shortest == null || w.length() < stats.shortest.length()) {
                stats.shortest = w;
            }
            if (stats.longest == null || w.length() > stats.longest.length()) {
                stats.longest = w;
            }
        }
        // With "Object stats = new Object() {...}" the two lines below would not compile.
        return stats.shortest + "/" + stats.longest;
    }

    /**
     * An anonymous class with a method, called through var (again impossible through Object).
     *
     * @param base value to add
     * @return base + 1 computed by the anonymous object's own method
     */
    public static int anonymousMethod(int base) {
        var adder = new Object() {
            int plusOne(int x) {
                return x + 1;
            }
        };
        return adder.plusOne(base);
    }

    /**
     * An intersection type: the conditional mixes an Integer and a String, so the inferred type
     * is (roughly) {@code Serializable & Comparable<...>}; through var both views stay usable
     * without a cast.
     *
     * @param number whether to pick the number
     * @return a description using both Serializable and Comparable members of the same variable
     */
    public static String intersection(boolean number) {
        var value = number ? Integer.valueOf(7) : "seven"; // lub(Integer, String): Serializable & Comparable<...>
        Serializable asSerializable = value;           // works: value is Serializable
        Comparable<?> asComparable = value;            // works: value is Comparable too
        return asSerializable.getClass().getSimpleName() + " is Serializable and Comparable: "
                + (asComparable != null);
    }

    /**
     * Grouping words by first letter, with var removing the noisy generic types but keeping them.
     *
     * @param words words to group
     * @return a sorted map letter -&gt; words
     */
    public static Map<Character, List<String>> groupByFirstLetter(List<String> words) {
        var groups = new TreeMap<Character, List<String>>();
        Function<String, Character> firstLetter = s -> s.charAt(0); // lambdas still need a declared target type
        for (var w : words) {
            groups.computeIfAbsent(firstLetter.apply(w), k -> new ArrayList<>()).add(w);
        }
        return groups;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== var with non-denotable types (JEP 286, Standard in Java 10) ==");
        out.println("anonymous tuple shortest/longest: " + adHocTuple(List.of("kotlin", "go", "java", "scala")));
        out.println("anonymous method plusOne(41): " + anonymousMethod(41));
        out.println("intersection (number): " + intersection(true));
        out.println("intersection (text):   " + intersection(false));
        out.println("grouped: " + groupByFirstLetter(List.of("apple", "avocado", "banana", "blueberry", "cherry")));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
