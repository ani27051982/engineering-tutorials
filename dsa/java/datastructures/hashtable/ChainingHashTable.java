package datastructures.hashtable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * A hash table with separate chaining: an array of buckets, each bucket a list ("chain") of the
 * entries whose keys hash to it.
 *
 * <p><b>Bucket function.</b> {@code bucket(key) = floorMod(key.hashCode(), capacity)}. For
 * {@link Integer} keys {@code hashCode()} is the value itself, so 1, 9, 17 and -7 all land in
 * bucket 1 of an 8-slot table: real collisions to learn from. The floored modulo matters for
 * negative keys: Java's {@code -1 % 8} is {@code -1}, an invalid index, while
 * {@code Math.floorMod(-1, 8)} is 7. ({@link java.util.HashMap} additionally mixes the high bits
 * of the hash; this lesson keeps the identity so collisions are predictable.)
 *
 * <p><b>Load factor.</b> Capacity starts at 8. Before a NEW key is added, if
 * {@code 4 * (size + 1) > 3 * capacity} (load factor above 3/4, compared in integers to avoid
 * floating point) the capacity doubles and every entry is re-bucketed, because its bucket depends
 * on the capacity. Updating an existing key never resizes. The table never shrinks.
 *
 * <p>Invariants: every entry sits in chain {@code bucket(key)}; keys are unique;
 * {@code size} equals the total chain length; {@code 4 * size <= 3 * capacity}.
 *
 * <p>Complexity: put, get, contains, remove O(1) expected (chains stay short when keys spread
 * out), O(n) worst case (every key in one chain); a resize is O(n) but amortised O(1) per put;
 * keys and items O(n log n) because they are sorted. Space O(n + capacity).
 *
 * @param <K> key type; ordering is needed only to return {@link #keys()} sorted
 * @param <V> value type
 *
 * @author Animesh Kumar Dubey
 */
public final class ChainingHashTable<K extends Comparable<? super K>, V> {

    private static final int INITIAL_CAPACITY = 8;

    /** A mutable entry inside a chain (the public {@link Entry} is an immutable snapshot). */
    private static final class Node<K, V> {
        final K key;
        V value;

        Node(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }

    private List<List<Node<K, V>>> buckets = emptyBuckets(INITIAL_CAPACITY);
    private int size;

    /** Creates an empty table with capacity 8. */
    public ChainingHashTable() {
    }

    /**
     * Maps {@code key} to {@code value}. O(1) expected.
     *
     * @param key   the key (not {@code null})
     * @param value the value
     * @return {@code true} if the key was new, {@code false} if an existing value was replaced
     */
    public boolean put(K key, V value) {
        Node<K, V> existing = findNode(key);
        if (existing != null) {
            existing.value = value; // update in place: no growth, no size change
            return false;
        }
        if (4L * (size + 1) > 3L * buckets.size()) {
            resize(buckets.size() * 2);
        }
        buckets.get(bucket(key, buckets.size())).add(new Node<>(key, value)); // end of the chain
        size++;
        return true;
    }

    /**
     * The value stored under {@code key}. O(1) expected.
     *
     * @param key the key
     * @return its value
     * @throws NoSuchElementException if the key is absent
     */
    public V get(K key) {
        Node<K, V> node = findNode(key);
        if (node == null) {
            throw new NoSuchElementException("no key " + key);
        }
        return node.value;
    }

    /**
     * Whether {@code key} is present. O(1) expected.
     *
     * @param key the key
     * @return {@code true} if present
     */
    public boolean contains(K key) {
        return findNode(key) != null;
    }

    /**
     * Removes {@code key} and its value. O(1) expected.
     *
     * @param key the key
     * @return {@code true} if it was removed, {@code false} if it was absent
     */
    public boolean remove(K key) {
        boolean removed = buckets.get(bucket(key, buckets.size())).removeIf(n -> n.key.equals(key));
        if (removed) {
            size--;
        }
        return removed;
    }

    /**
     * Number of keys. O(1).
     *
     * @return the size
     */
    public int size() {
        return size;
    }

    /**
     * Whether the table has no keys. O(1).
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return size == 0;
    }

    /**
     * Number of buckets. O(1).
     *
     * @return the capacity
     */
    public int capacity() {
        return buckets.size();
    }

    /**
     * All keys in ascending order (a hash table has no natural order, so we sort). O(n log n).
     *
     * @return a new sorted list
     */
    public List<K> keys() {
        return items().stream().map(Entry::key).toList();
    }

    /**
     * All entries sorted by key. O(n log n).
     *
     * @return a new list of snapshots
     */
    public List<Entry<K, V>> items() {
        List<Entry<K, V>> out = new ArrayList<>(size);
        for (List<Node<K, V>> chain : buckets) {
            for (Node<K, V> n : chain) {
                out.add(new Entry<>(n.key, n.value));
            }
        }
        out.sort(Comparator.comparing(Entry::key));
        return out;
    }

    /**
     * The bucket of {@code key} in a table of {@code capacity} buckets: the floored modulo of its
     * hash code, so negative hashes still give an index in {@code [0, capacity)}. O(1).
     *
     * @param key      the key
     * @param capacity number of buckets, {@code > 0}
     * @return the bucket index
     */
    static int bucket(Object key, int capacity) {
        return Math.floorMod(key.hashCode(), capacity);
    }

    private Node<K, V> findNode(K key) {
        for (Node<K, V> n : buckets.get(bucket(key, buckets.size()))) {
            if (n.key.equals(key)) {
                return n;
            }
        }
        return null;
    }

    /** Re-buckets every entry: old buckets 0..cap-1, each chain front to back. O(n + capacity). */
    private void resize(int newCapacity) {
        List<List<Node<K, V>>> bigger = emptyBuckets(newCapacity);
        for (List<Node<K, V>> chain : buckets) {
            for (Node<K, V> n : chain) {
                bigger.get(bucket(n.key, newCapacity)).add(n);
            }
        }
        buckets = bigger;
    }

    private static <K, V> List<List<Node<K, V>>> emptyBuckets(int capacity) {
        List<List<Node<K, V>>> out = new ArrayList<>(capacity);
        for (int i = 0; i < capacity; i++) {
            out.add(new ArrayList<>());
        }
        return out;
    }

    /**
     * Demo of both hash tables in this lesson: integer keys 1, 9, 17 and -7 collide in bucket 1
     * of an 8-slot table, which chaining keeps in one list and linear probing spreads over the
     * next free slots. Shows put/update, get, remove (a tombstone in probing), the resize at load
     * factor 3/4, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.hashtable.ChainingHashTable}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Hash table: separate chaining ==");
        ChainingHashTable<Integer, String> t = new ChainingHashTable<>();
        // Integer.hashCode() is the value, so floorMod(k, 8) == 1 for all four keys: one long chain.
        t.put(1, "one");
        t.put(9, "nine");
        t.put(17, "seventeen");
        t.put(-7, "minus seven");
        System.out.println("put 1, 9, 17, -7 (all bucket 1) -> size " + t.size() + ", capacity " + t.capacity() + ", keys " + t.keys());
        System.out.println("put(1, \"uno\") -> " + t.put(1, "uno") + " (existing key, value replaced)");
        System.out.println("get(1) -> " + t.get(1) + ", get(17) -> " + t.get(17));
        System.out.println("remove(9) -> " + t.remove(9) + ", contains(9) -> " + t.contains(9));
        t.put(2, "two");
        t.put(3, "three");
        t.put(4, "four");
        // Adding the 7th key would push the load factor past 3/4 of 8, so the table doubles first.
        t.put(5, "five");
        System.out.println("put 2, 3, 4, 5 -> size " + t.size() + ", capacity " + t.capacity() + " (resized)");
        System.out.println("items -> " + entries(t.items()));
        try {
            t.get(42);
        } catch (NoSuchElementException e) {
            System.out.println("get(42) -> error: " + e.getMessage());
        }

        System.out.println("== Hash table: linear probing ==");
        LinearProbingHashTable<Integer, String> p = new LinearProbingHashTable<>();
        p.put(1, "one");
        p.put(9, "nine");   // slot 1 taken, probes on to slot 2
        p.put(17, "seventeen"); // slots 1 and 2 taken, lands in 3
        System.out.println("put 1, 9, 17 -> size " + p.size() + ", capacity " + p.capacity() + ", empty slots " + p.emptySlots());
        // Removing 9 leaves a tombstone: emptying slot 2 would cut the probe path from 1 to 17.
        System.out.println("remove(9) -> " + p.remove(9) + ", get(17) still -> " + p.get(17) + ", empty slots still " + p.emptySlots() + " (a tombstone is not empty)");
        System.out.println("put(9, \"nueve\") -> " + p.put(9, "nueve") + ", items " + entries(p.items()));
        // Edge case: removing a missing key is not an error, it just reports false.
        System.out.println("remove(100) -> " + p.remove(100) + ", isEmpty -> " + p.isEmpty());
        try {
            p.get(100);
        } catch (NoSuchElementException e) {
            System.out.println("get(100) -> error: " + e.getMessage());
        }
    }

    /** Formats entries as {@code [1=uno, 17=seventeen]}. */
    private static String entries(List<Entry<Integer, String>> items) {
        List<String> out = new ArrayList<>();
        for (Entry<Integer, String> e : items) {
            out.add(e.key() + "=" + e.value());
        }
        return out.toString();
    }
}
