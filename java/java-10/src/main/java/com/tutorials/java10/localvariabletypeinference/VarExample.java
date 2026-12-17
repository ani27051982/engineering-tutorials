package com.tutorials.java10.localvariabletypeinference;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Local-variable type inference with {@code var} (JEP 286, Standard in Java 10): the basic rules.
 *
 * <p>{@code var} lets the compiler infer the type of a <em>local variable</em> from its
 * initializer: {@code var orders = new ArrayList<Order>();} declares an
 * {@code ArrayList<Order>}. The variable is still statically typed: the type is fixed at compile
 * time and written into the class file exactly as if you had spelled it out. Nothing becomes
 * dynamic.
 *
 * <p><strong>Problem solved:</strong> long, repeated type names
 * ({@code Map<String, List<Integer>> byCustomer = new HashMap<String, List<Integer>>();})
 * that add noise without adding information.
 *
 * <p>Where {@code var} is allowed:
 * <ul>
 *   <li>local variables with an initializer;</li>
 *   <li>the index of a classic {@code for} loop and the variable of an enhanced {@code for};</li>
 *   <li>try-with-resources resources.</li>
 * </ul>
 * Where it is <em>not</em> allowed (compile errors, see {@code CompilerRulesIntegrationTest}):
 * fields, method parameters, return types, catch parameters, variables without an initializer,
 * {@code var x = null;}, array initializers ({@code var a = {1, 2};}), lambdas and method references
 * without a target type, and (in Java 10) lambda parameters; Java 11 allows {@code (var x) -> ...}.
 *
 * <p>{@code var} is a <em>reserved type name</em>, not a keyword: variables, methods and
 * packages called {@code var} still compile; only types called {@code var} are rejected.
 *
 * @author Animesh Kumar Dubey
 */
public final class VarExample {

    private VarExample() {
    }

    /**
     * The everyday use: let the right-hand side say the type once.
     *
     * @param lines "customer:amount" lines
     * @return total amount per customer, sorted by customer
     */
    public static Map<String, Integer> totalsPerCustomer(List<String> lines) {
        // Without var: Map<String, Integer> totals = new TreeMap<>();
        var totals = new TreeMap<String, Integer>(); // inferred: TreeMap<String, Integer>
        for (var line : lines) {                     // inferred: String (enhanced for)
            var parts = line.split(":");             // inferred: String[]
            var amount = Integer.parseInt(parts[1]); // inferred: int (a primitive, no boxing)
            totals.merge(parts[0], amount, Integer::sum);
        }
        return totals;
    }

    /**
     * {@code var} in a classic for loop and in try-with-resources.
     *
     * @param text multi-line text
     * @return the lines, each prefixed with its 1-based number
     * @throws IOException never for a StringReader, but readLine declares it
     */
    public static List<String> numberLines(String text) throws IOException {
        var result = new ArrayList<String>();
        try (var reader = new BufferedReader(new StringReader(text))) { // inferred: BufferedReader
            var line = reader.readLine();
            for (var i = 1; line != null; i++) {                        // inferred: int
                result.add(i + ": " + line);
                line = reader.readLine();
            }
        }
        return result;
    }

    /**
     * The inferred type is the type of the initializer, not an interface you might have meant.
     * {@code var list = new ArrayList<String>()} is an {@code ArrayList}, so ArrayList-only
     * methods such as {@code trimToSize} are available, and a later assignment of a
     * {@code LinkedList} would not compile.
     *
     * @return the static class of two variables, as javac inferred them
     */
    public static String inferredIsTheConcreteType() {
        var list = new ArrayList<String>();
        list.trimToSize(); // compiles only because list is an ArrayList, not a List
        List<String> declared = new ArrayList<>();
        // declared.trimToSize(); would not compile: the declared type is List.
        return "var list: " + list.getClass().getSimpleName() + " (trimToSize available), declared: List";
    }

    /**
     * Diamond plus var infers {@code Object} type arguments: the classic pitfall.
     *
     * @return what each map accepts
     */
    public static String diamondPitfall() {
        var objects = new HashMap<>();             // HashMap<Object, Object>: nothing to infer from
        objects.put(1, "one");
        objects.put("two", 2.0);                   // compiles, because keys and values are Object
        var typed = new HashMap<String, Integer>(); // say the type arguments once, on the right
        typed.put("one", 1);
        // typed.put(1, "one"); would not compile
        return "new HashMap<>() with var holds " + objects.size() + " mixed entries; typed map holds " + typed.size();
    }

    /**
     * Literals and numeric promotion: {@code var} takes exactly the literal's type, which can surprise.
     *
     * @return the inferred type of several literals, found through boxing
     */
    public static List<String> literalTypes() {
        var i = 1;        // int
        var l = 1L;       // long
        var d = 1.0;      // double
        var f = 1.0f;     // float
        var c = 'x';      // char
        var b = (byte) 1; // byte: a cast is the way to get a narrower type
        var sum = b + b;  // int! binary numeric promotion happens before inference
        var result = new ArrayList<String>();
        for (Object boxed : new Object[] {i, l, d, f, c, b, sum}) {
            result.add(boxed.getClass().getSimpleName());
        }
        return result;
    }

    /**
     * {@code var} is a reserved type name, not a keyword: these declarations still compile.
     *
     * @return a value read from a variable named var
     */
    public static String varIsNotAKeyword() {
        var var = "a variable called var"; // legal: only a TYPE may not be called var
        return var;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Local-variable type inference: var (JEP 286, Standard in Java 10) ==");
        out.println("totalsPerCustomer: " + totalsPerCustomer(List.of("ann:5", "bob:7", "ann:3")));
        try {
            out.println("numberLines: " + numberLines("alpha\nbeta"));
        } catch (IOException e) {
            out.println("unexpected: " + e);
        }
        out.println(inferredIsTheConcreteType());
        out.println(diamondPitfall());
        out.println("literal types (int, long, double, float, char, byte, byte+byte): " + literalTypes());
        out.println("var as a variable name: " + varIsNotAKeyword());
        out.println("not allowed: fields, parameters, return types, no initializer, null, {1, 2}, lambdas without target");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
