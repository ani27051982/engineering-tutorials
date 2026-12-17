package com.tutorials.java21.sequencedcollections;

import java.io.PrintStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedCollection;
import java.util.SequencedMap;
import java.util.SequencedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Sequenced collections (JEP 431, standard in Java 21): one set of interfaces for "collections
 * with a defined encounter order", with uniform first/last access and a reversed view.
 *
 * <p>Before Java 21 every ordered collection spelled "first element" differently:
 * {@code list.get(0)}, {@code deque.getFirst()}, {@code sortedSet.first()},
 * {@code linkedHashSet.iterator().next()}; and getting the last element of a
 * {@code LinkedHashSet} meant iterating the whole set. Java 21 adds three interfaces retrofitted
 * into the existing hierarchy:
 * <ul>
 *   <li>{@link SequencedCollection}: {@code getFirst, getLast, addFirst, addLast, removeFirst,
 *       removeLast, reversed} (implemented by {@code List}, {@code Deque}, {@code LinkedHashSet}, ...);</li>
 *   <li>{@link SequencedSet}: a sequenced collection without duplicates
 *       ({@code LinkedHashSet}, {@code SortedSet}); {@code reversed()} returns a {@code SequencedSet};</li>
 *   <li>{@link SequencedMap}: {@code firstEntry, lastEntry, pollFirstEntry, putFirst, putLast,
 *       sequencedKeySet, sequencedValues, sequencedEntrySet, reversed}
 *       ({@code LinkedHashMap}, {@code SortedMap}).</li>
 * </ul>
 * {@code reversed()} is a <em>view</em>: writes through it change the original collection.
 *
 * @author Animesh Kumar Dubey
 */
public final class SequencedCollectionsExample {

    private SequencedCollectionsExample() {
    }

    /**
     * Returns "first..last" for any sequenced collection: one method now works for lists, deques,
     * linked sets and sorted sets alike.
     *
     * @param collection a non-empty sequenced collection
     * @param <E> element type
     * @return a description such as "a..c"
     * @throws java.util.NoSuchElementException if the collection is empty
     */
    public static <E> String firstAndLast(SequencedCollection<E> collection) {
        return collection.getFirst() + ".." + collection.getLast();
    }

    /**
     * Demonstrates that {@code reversed()} is a live view: adding to the reversed view's front adds
     * to the original's end.
     *
     * @return the original list after writing through the reversed view
     */
    public static List<String> writeThroughReversedView() {
        List<String> list = new ArrayList<>(List.of("a", "b", "c"));
        List<String> reversed = list.reversed();
        reversed.addFirst("z"); // front of the reversed view == end of the original
        return list;            // [a, b, c, z]
    }

    /**
     * Shows {@code LinkedHashSet.addFirst}: an element that is already present is moved, not duplicated.
     *
     * @return the set after moving "c" to the front and adding "x" at the end
     */
    public static SequencedSet<String> repositionInLinkedHashSet() {
        LinkedHashSet<String> set = new LinkedHashSet<>(List.of("a", "b", "c"));
        set.addFirst("c"); // already present -> repositioned to the front
        set.addLast("x");
        return set;        // [c, a, b, x]
    }

    /**
     * Uses the new {@link SequencedMap} methods on a {@link LinkedHashMap}.
     *
     * @return a log of the operations
     */
    public static List<String> linkedHashMapOperations() {
        LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
        map.put("b", 2);
        map.put("c", 3);
        map.putFirst("a", 1);   // insert at the front (new in 21)
        map.putLast("b", 20);   // existing key: value replaced AND moved to the end
        List<String> log = new ArrayList<>();
        log.add("map = " + map);
        log.add("firstEntry = " + map.firstEntry() + ", lastEntry = " + map.lastEntry());
        log.add("reversed = " + map.reversed());
        log.add("sequencedKeySet().reversed() = " + map.sequencedKeySet().reversed());
        Map.Entry<String, Integer> polled = map.pollFirstEntry(); // remove and return
        log.add("pollFirstEntry = " + polled + ", now " + map);
        return log;
    }

    /**
     * Sorted collections are sequenced too, but their order is defined by the comparator, so
     * {@code addFirst}/{@code putFirst} make no sense and throw {@link UnsupportedOperationException}.
     *
     * @return what happened when calling addFirst on a TreeSet
     */
    public static String addFirstOnSortedSet() {
        TreeSet<Integer> sorted = new TreeSet<>(List.of(3, 1, 2));
        try {
            sorted.addFirst(0);
            return "accepted";
        } catch (UnsupportedOperationException e) {
            return "UnsupportedOperationException (order comes from the comparator)";
        }
    }

    /**
     * An unmodifiable sequenced view: {@link Collections#unmodifiableSequencedCollection} and
     * friends are new wrappers in Java 21.
     *
     * @return the outcome of trying to modify the wrapper
     */
    public static String unmodifiableSequencedView() {
        SequencedCollection<String> view =
                Collections.unmodifiableSequencedCollection(new ArrayDeque<>(List.of("x", "y")));
        try {
            view.addFirst("w");
            return "modified";
        } catch (UnsupportedOperationException e) {
            return "unmodifiable, last=" + view.getLast();
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Sequenced collections (standard in Java 21, JEP 431) ==");
        Deque<String> deque = new ArrayDeque<>(List.of("d1", "d2", "d3"));
        out.println("List: " + firstAndLast(List.of("a", "b", "c")));
        out.println("Deque: " + firstAndLast(deque));
        out.println("LinkedHashSet: " + firstAndLast(new LinkedHashSet<>(List.of("x", "y", "z"))));
        out.println("TreeSet: " + firstAndLast(new TreeSet<>(List.of(5, 1, 3))));
        out.println("List.of(1,2,3).reversed() = " + List.of(1, 2, 3).reversed());
        out.println("write through reversed view -> " + writeThroughReversedView());
        out.println("LinkedHashSet addFirst/addLast -> " + repositionInLinkedHashSet());
        linkedHashMapOperations().forEach(out::println);
        TreeMap<String, Integer> tree = new TreeMap<>(Map.of("k1", 1, "k2", 2));
        out.println("TreeMap firstEntry = " + tree.firstEntry() + ", reversed = " + tree.reversed());
        out.println("TreeSet.addFirst -> " + addFirstOnSortedSet());
        out.println("unmodifiableSequencedCollection -> " + unmodifiableSequencedView());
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
