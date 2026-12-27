package com.tutorials.java9.collectionfactories;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Convenience factory methods for collections (JEP 269, Standard in Java 9):
 * {@code List.of}, {@code Set.of}, {@code Map.of}, {@code Map.ofEntries} and {@code Map.entry}.
 *
 * <p><strong>Problem solved:</strong> a small constant collection used to take
 * {@code Collections.unmodifiableList(Arrays.asList(...))} or a static block with
 * {@code add} calls. Now it is one expression.
 *
 * <p>The returned collections are <em>truly immutable</em> (not views) and have strict rules,
 * each shown below because each surprises people:
 * <ul>
 *   <li>any mutator ({@code add}, {@code put}, {@code set}, {@code remove}, {@code clear},
 *       {@code sort}) throws {@link UnsupportedOperationException};</li>
 *   <li>{@code null} elements, keys or values are rejected with {@link NullPointerException}, and so
 *       is the query {@code contains(null)} on the List and Set implementations;</li>
 *   <li>{@code Set.of} with a duplicate element and {@code Map.of} with a duplicate key throw
 *       {@link IllegalArgumentException} (it is almost certainly a bug in a literal);</li>
 *   <li>iteration order of {@code Set.of}/{@code Map.of} is unspecified and deliberately
 *       <em>randomized per JVM run</em>, so never rely on it (this class prints them sorted).</li>
 * </ul>
 * {@code Map.of} has overloads for up to 10 key-value pairs; use {@code Map.ofEntries} beyond that.
 *
 * @author Animesh Kumar Dubey
 */
public final class CollectionFactoriesExample {

    private CollectionFactoriesExample() {
    }

    /** Weekend days as an immutable list. */
    public static final List<String> WEEKEND = List.of("SAT", "SUN");

    /** HTTP methods that are safe, as an immutable set. */
    public static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    /** Up to ten pairs fit Map.of. */
    public static final Map<String, Integer> PORTS = Map.of("http", 80, "https", 443, "ssh", 22);

    /** Beyond ten pairs (or for readability) use Map.ofEntries with Map.entry. */
    public static final Map<Integer, String> STATUS = Map.ofEntries(
            Map.entry(200, "OK"),
            Map.entry(201, "Created"),
            Map.entry(404, "Not Found"),
            Map.entry(500, "Internal Server Error"));

    /**
     * Tries a mutator and reports what happened.
     *
     * @param action the mutation to attempt
     * @return the exception's simple class name, or "allowed"
     */
    public static String attempt(Runnable action) {
        try {
            action.run();
            return "allowed";
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName();
        }
    }

    /**
     * Collects the outcome of every rule in one list.
     *
     * @return "rule -> outcome" lines
     */
    public static List<String> rules() {
        List<String> out = new ArrayList<>();
        out.add("List.of(...).add          -> " + attempt(() -> WEEKEND.add("MON")));
        out.add("List.of(...).set          -> " + attempt(() -> WEEKEND.set(0, "MON")));
        out.add("Map.of(...).put           -> " + attempt(() -> PORTS.put("ftp", 21)));
        out.add("List.of(\"a\", null)        -> " + attempt(() -> List.of("a", null)));
        out.add("Map.of(\"k\", null)         -> " + attempt(() -> Map.of("k", null)));
        out.add("List.of(...).contains(null) -> " + attempt(() -> WEEKEND.contains(null)));
        out.add("Set.of(\"a\", \"a\")          -> " + attempt(() -> Set.of("a", "a")));
        out.add("Map.of(\"k\",1,\"k\",2)       -> " + attempt(() -> Map.of("k", 1, "k", 2)));
        out.add("List.of(\"a\",\"a\") dups ok  -> " + attempt(() -> List.of("a", "a")));
        return out;
    }

    /**
     * Contrast: an unmodifiable <em>view</em> changes when its backing list changes; List.of
     * has no backing collection: it keeps its own copy of what it was given.
     *
     * @return the view before and after the backing list changes
     */
    public static String viewVersusImmutable() {
        List<String> backing = new ArrayList<>(List.of("x"));
        List<String> view = java.util.Collections.unmodifiableList(backing);
        String before = view.toString();
        backing.add("y");
        return "unmodifiable view before=" + before + " after backing.add=" + view;
    }

    /**
     * Prints a set/map in a stable order, because Set.of/Map.of iteration order changes between runs.
     *
     * @return the safe methods and ports, sorted
     */
    public static String sortedViews() {
        return "SAFE_METHODS sorted=" + new TreeSet<>(SAFE_METHODS) + ", PORTS sorted=" + new TreeMap<>(PORTS)
                + ", STATUS sorted=" + new TreeMap<>(STATUS);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Collection factory methods (JEP 269, Standard in Java 9) ==");
        out.println("WEEKEND=" + WEEKEND + " (List.of keeps insertion order)");
        out.println(sortedViews());
        for (String rule : rules()) {
            out.println(rule);
        }
        out.println(viewVersusImmutable());
        out.println("Map.entry(\"k\", 1) = " + Map.entry("k", 1));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
