package com.tutorials.java10.unmodifiablecopies;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Unmodifiable copies (Standard in Java 10, JDK-8177290): {@code List.copyOf},
 * {@code Set.copyOf}, {@code Map.copyOf}, and the collectors
 * {@code Collectors.toUnmodifiableList/Set/Map}.
 *
 * <p><strong>Problem solved:</strong> a class that receives a collection should keep its own
 * immutable snapshot (a "defensive copy"), so the caller cannot change its state afterwards.
 * Before Java 10 that took {@code Collections.unmodifiableList(new ArrayList<>(input))}: two
 * objects and an easy-to-forget step. And {@code Collections.unmodifiableList(input)} alone is
 * only a <em>view</em>: later changes to {@code input} still show through.
 *
 * <p>The copies behave like Java 9's {@code List.of}: immutable, no nulls allowed (a null
 * element throws {@link NullPointerException}), and {@code copyOf} of a collection that is
 * already an immutable {@code List.of}/{@code copyOf} result may return the same instance
 * (no copy needed). {@code Set.copyOf} silently drops duplicates (unlike
 * {@code Set.of}, which throws). A map has no duplicate keys to drop, so {@code Map.copyOf} throws
 * {@link IllegalArgumentException} if it meets two equal ones (from an {@code IdentityHashMap}, say).
 * {@code Collectors.toUnmodifiableMap} throws on duplicate keys unless you pass a merge function.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnmodifiableCopiesExample {

    private UnmodifiableCopiesExample() {
    }

    /** A small value class that keeps a defensive copy of the tags it is given. */
    public static final class Article {
        private final String title;
        private final List<String> tags;

        /**
         * Creates the article; the tags list is copied, so the caller can keep changing theirs.
         *
         * @param title title
         * @param tags tags (no null elements)
         */
        public Article(String title, List<String> tags) {
            this.title = title;
            this.tags = List.copyOf(tags); // Java 10: one call, immutable, null-checked
        }

        /**
         * Returns the tags. Safe to hand out: the list is immutable.
         *
         * @return the tags
         */
        public List<String> tags() {
            return tags;
        }

        @Override
        public String toString() {
            return title + " " + tags;
        }
    }

    /**
     * Shows that a copy is a snapshot while an unmodifiable view follows its source.
     *
     * @return what each one contains after the source changed
     */
    public static String copyVersusView() {
        var source = new ArrayList<>(List.of("a"));
        var view = Collections.unmodifiableList(source); // Java 1.2: a read-only window
        var copy = List.copyOf(source);                   // Java 10: a snapshot
        source.add("b");
        return "after source.add: view=" + view + " copy=" + copy;
    }

    /**
     * copyOf of an already-immutable list may return the very same object (cheap).
     *
     * @return whether the identity was preserved for an immutable and for a mutable source
     */
    public static String copyOfAvoidsNeedlessCopies() {
        var immutable = List.of(1, 2);
        var mutable = new ArrayList<>(immutable);
        return "copyOf(List.of) same instance: " + (List.copyOf(immutable) == immutable)
                + ", copyOf(ArrayList) same instance: " + (List.copyOf(mutable) == (Object) mutable);
    }

    /**
     * Set.copyOf de-duplicates quietly; Map.copyOf copies the entries. The result is printed sorted because their
     * iteration order is unspecified.
     *
     * @return the sorted contents of both copies
     */
    public static String setAndMapCopies() {
        var withDuplicates = Arrays.asList("x", "y", "x");
        var set = Set.copyOf(withDuplicates);
        var source = new HashMap<String, Integer>();
        source.put("one", 1);
        source.put("two", 2);
        var map = Map.copyOf(source);
        return "Set.copyOf" + withDuplicates + " -> " + new TreeSet<>(set)
                + ", Map.copyOf -> " + new TreeMap<>(map);
    }

    /**
     * Collectors.toUnmodifiableList / Set / Map: collect straight into immutable results.
     *
     * @param words input words
     * @return the three collected results, sets and maps sorted for printing
     */
    public static String unmodifiableCollectors(List<String> words) {
        List<String> upper = words.stream().map(String::toUpperCase).collect(Collectors.toUnmodifiableList());
        Set<Integer> lengths = words.stream().map(String::length).collect(Collectors.toUnmodifiableSet());
        // With duplicate keys possible, give a merge function; without one, a duplicate key throws.
        Map<Integer, String> byLength = words.stream()
                .collect(Collectors.toUnmodifiableMap(String::length, w -> w, (a, b) -> a + "+" + b));
        return "list=" + upper + " set=" + new TreeSet<>(lengths) + " map=" + new TreeMap<>(byLength);
    }

    /**
     * Runs an action and reports the exception it throws, for the demo.
     *
     * @param action the action
     * @return "ok" or the exception's simple name
     */
    public static String attempt(Runnable action) {
        try {
            action.run();
            return "ok";
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName();
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Unmodifiable copies: List/Set/Map.copyOf, Collectors.toUnmodifiable* (Standard in Java 10) ==");
        var callerTags = new ArrayList<>(List.of("java", "jdk10"));
        var article = new Article("var arrives", callerTags);
        callerTags.add("changed-later");
        out.println("article keeps its own copy: " + article);
        out.println("article.tags().add -> " + attempt(() -> article.tags().add("x")));
        out.println(copyVersusView());
        out.println(copyOfAvoidsNeedlessCopies());
        out.println(setAndMapCopies());
        out.println("List.copyOf([a, null]) -> " + attempt(() -> List.copyOf(Arrays.asList("a", null))));
        out.println(unmodifiableCollectors(List.of("go", "java", "c", "rust")));
        out.println("toUnmodifiableMap with duplicate key, no merge -> " + attempt(() ->
                List.of("aa", "bb").stream().collect(Collectors.toUnmodifiableMap(String::length, w -> w))));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
