package com.tutorials.java19.collectionsizing;

import java.io.PrintStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;

/**
 * New in Java 19 (Standard, API): factory methods that create hash-based collections sized for
 * an expected number of <em>elements</em>.
 *
 * <p>The constructor {@code new HashMap<>(n)} takes an initial <em>capacity</em> (number of
 * buckets), not a number of entries. With the default load factor 0.75 the map resizes once it
 * holds more than {@code capacity * 0.75} entries, so {@code new HashMap<>(100)} (capacity 128,
 * threshold 96) still rehashes when the 97th entry arrives. Code that "pre-sizes" a map this
 * way is quietly wrong; Guava had {@code Maps.newHashMapWithExpectedSize} for years. Java 19
 * adds the same to the JDK:
 * <ul>
 *   <li>{@link HashMap#newHashMap(int)}, {@link LinkedHashMap#newLinkedHashMap(int)},
 *       {@link WeakHashMap#newWeakHashMap(int)};</li>
 *   <li>{@link HashSet#newHashSet(int)}, {@link LinkedHashSet#newLinkedHashSet(int)}.</li>
 * </ul>
 * Each computes a capacity large enough that {@code numMappings} entries fit without a resize.
 * The JDK itself was fixed in many places where the constructor had been misused.
 *
 * @author Animesh Kumar Dubey
 */
public final class PresizedCollections {

    private PresizedCollections() {
    }

    /**
     * The capacity {@code newHashMap(expected)} asks for: the smallest table whose 0.75 threshold
     * is at least {@code expected}, i.e. {@code ceil(expected / 0.75)}, rounded up to a power
     * of two by HashMap itself.
     */
    public static int capacityFor(int expected) {
        if (expected < 0) {
            throw new IllegalArgumentException("expected must be >= 0");
        }
        int raw = (int) Math.ceil(expected / 0.75);
        return tableSizeFor(raw);
    }

    /** What HashMap does with a requested capacity: round up to a power of two (1 to 2^30). */
    public static int tableSizeFor(int capacity) {
        int n = -1 >>> Integer.numberOfLeadingZeros(Math.max(capacity, 1) - 1);
        return n < 0 ? 1 : Math.min(n, (1 << 30) - 1) + 1;
    }

    /** Resize threshold of a table of {@code capacity} buckets with load factor 0.75. */
    public static int threshold(int capacity) {
        return (int) (capacity * 0.75f);
    }

    /** Counts words with a map pre-sized for {@code words.size()} distinct words (worst case). */
    public static Map<String, Integer> wordCounts(List<String> words) {
        Map<String, Integer> counts = HashMap.newHashMap(words.size());
        for (String word : words) {
            counts.merge(word, 1, Integer::sum);
        }
        return counts;
    }

    /** First occurrences in encounter order, using a pre-sized LinkedHashSet. */
    public static Set<String> distinctInOrder(List<String> words) {
        Set<String> seen = LinkedHashSet.newLinkedHashSet(words.size());
        seen.addAll(words);
        return seen;
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 19, API] HashMap.newHashMap / HashSet.newHashSet & co.");
        for (int expected : new int[] {12, 13, 96, 97, 100}) {
            int oldCapacity = tableSizeFor(expected);
            int newCapacity = capacityFor(expected);
            out.printf(java.util.Locale.ROOT,
                    "expected %3d entries: new HashMap<>(%d) -> capacity %3d (resizes after %3d) | newHashMap(%d) -> capacity %3d (resizes after %3d)%n",
                    expected, expected, oldCapacity, threshold(oldCapacity), expected, newCapacity, threshold(newCapacity));
        }
        List<String> words = List.of("to", "be", "or", "not", "to", "be");
        // TreeMap only to print in sorted order; the counting map itself is a HashMap.
        out.println("wordCounts = " + new TreeMap<>(wordCounts(words)));
        out.println("distinctInOrder = " + distinctInOrder(words));
        Set<Integer> set = HashSet.newHashSet(0);
        set.add(1);
        out.println("HashSet.newHashSet(0) still grows: " + set);
        try {
            HashMap.newHashMap(-1);
        } catch (IllegalArgumentException e) {
            out.println("HashMap.newHashMap(-1) -> IllegalArgumentException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
