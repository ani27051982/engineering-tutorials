package datastructures.hashtable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * A hash table with open addressing and linear probing: all entries live directly in one array
 * of slots. A key that finds its home slot taken tries the next slot, and the next, wrapping
 * around ({@code bucket, bucket + 1, bucket + 2, ...} mod capacity).
 *
 * <p>Each slot is EMPTY ({@code null}), a TOMBSTONE, or an entry. <b>Why tombstones?</b> A
 * lookup stops at the first EMPTY slot: "if the key were here, it would have been stored no
 * later than this". If {@code remove} simply emptied a slot in the middle of a cluster (say 9 in
 * the cluster 1, 9, 17), a later {@code get(17)} would stop at the hole and wrongly report 17 as
 * missing. A tombstone says "keep probing, but this slot may be reused".
 *
 * <p><b>Why tombstones count toward the load.</b> Tombstones are not EMPTY, so they lengthen
 * probes, and a table full of tombstones and entries has no EMPTY slot at all: a miss would
 * probe forever. Before storing a new key, if {@code 4 * (size + tombstones + 1) > 3 * capacity}
 * the table is rebuilt (live entries re-inserted in old slot order into an all-EMPTY array):
 * at double the capacity if the LIVE keys alone exceed the 3/4 load, otherwise at the same
 * capacity, which just clears the tombstones. So capacity depends only on the largest number of
 * live keys so far (exactly as in {@link ChainingHashTable}; it never shrinks) and at least a
 * quarter of the slots are always EMPTY.
 *
 * <p>Bucket function: {@code floorMod(key.hashCode(), capacity)}, identical to the chaining
 * table (identity for {@link Integer} keys; floored so negative keys work). Initial capacity 8.
 *
 * <p>Complexity: put, get, contains, remove O(1) expected while the load stays at most 3/4
 * (clusters stay short), O(n) worst case; a rebuild is O(capacity), amortised O(1) per put;
 * keys and items O(n log n). Space O(capacity).
 *
 * @param <K> key type; ordering is needed only to return {@link #keys()} sorted
 * @param <V> value type
 *
 * @author Animesh Kumar Dubey
 */
public final class LinearProbingHashTable<K extends Comparable<? super K>, V> {

    private static final int INITIAL_CAPACITY = 8;

    /** Marker for a deleted slot; compared by identity. */
    private static final Object TOMBSTONE = new Object();

    /** A stored entry; {@code value} changes on update. */
    private static final class Slot<K, V> {
        final K key;
        V value;

        Slot(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }

    /** Each element is {@code null} (EMPTY), {@link #TOMBSTONE} or a {@link Slot}. */
    private Object[] slots = new Object[INITIAL_CAPACITY];
    private int size;
    private int tombstones;

    /** Creates an empty table with capacity 8. */
    public LinearProbingHashTable() {
    }

    /**
     * Maps {@code key} to {@code value}. O(1) expected.
     *
     * @param key   the key (not {@code null})
     * @param value the value
     * @return {@code true} if the key was new, {@code false} if an existing value was replaced
     */
    public boolean put(K key, V value) {
        // Step 1: probe until the key or an EMPTY slot, remembering the first tombstone.
        int firstTombstone = -1;
        int index = ChainingHashTable.bucket(key, slots.length);
        while (slots[index] != null) {
            if (slots[index] == TOMBSTONE) {
                if (firstTombstone < 0) {
                    firstTombstone = index;
                }
            } else {
                Slot<K, V> slot = slotAt(index);
                if (slot.key.equals(key)) {
                    slot.value = value;
                    return false;
                }
            }
            index = (index + 1) % slots.length;
        }
        // Step 2: the key is new. Rebuild if live entries plus tombstones would pass 3/4.
        if (4L * (size + tombstones + 1) > 3L * slots.length) {
            boolean liveTooMany = 4L * (size + 1) > 3L * slots.length;
            rebuild(liveTooMany ? slots.length * 2 : slots.length);
            storeInFirstEmpty(key, value);
        } else if (firstTombstone >= 0) {
            // Step 3: reuse the first tombstone on the probe path (shorter future probes).
            slots[firstTombstone] = new Slot<>(key, value);
            tombstones--;
        } else {
            slots[index] = new Slot<>(key, value); // the EMPTY slot that ended the probe
        }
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
        int index = indexOf(key);
        if (index < 0) {
            throw new NoSuchElementException("no key " + key);
        }
        return slotAt(index).value;
    }

    /**
     * Whether {@code key} is present. O(1) expected.
     *
     * @param key the key
     * @return {@code true} if present
     */
    public boolean contains(K key) {
        return indexOf(key) >= 0;
    }

    /**
     * Removes {@code key}, leaving a TOMBSTONE (never EMPTY) so that probes for keys further
     * along the cluster still get past this slot. O(1) expected.
     *
     * @param key the key
     * @return {@code true} if it was removed, {@code false} if it was absent
     */
    public boolean remove(K key) {
        int index = indexOf(key);
        if (index < 0) {
            return false;
        }
        slots[index] = TOMBSTONE;
        size--;
        tombstones++;
        return true;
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
     * Number of slots. O(1).
     *
     * @return the capacity
     */
    public int capacity() {
        return slots.length;
    }

    /**
     * All keys in ascending order. O(n log n).
     *
     * @return a new sorted list
     */
    public List<K> keys() {
        return items().stream().map(Entry::key).toList();
    }

    /**
     * All entries sorted by key. O(capacity + n log n).
     *
     * @return a new list of snapshots
     */
    public List<Entry<K, V>> items() {
        List<Entry<K, V>> out = new ArrayList<>(size);
        for (int i = 0; i < slots.length; i++) {
            if (isLive(i)) {
                Slot<K, V> slot = slotAt(i);
                out.add(new Entry<>(slot.key, slot.value));
            }
        }
        out.sort(Comparator.comparing(Entry::key));
        return out;
    }

    /**
     * Number of EMPTY slots; exposed so tests can check that a probe always terminates.
     * O(capacity).
     *
     * @return how many slots are neither an entry nor a tombstone
     */
    public int emptySlots() {
        int empty = 0;
        for (Object slot : slots) {
            if (slot == null) {
                empty++;
            }
        }
        return empty;
    }

    /** Slot index of {@code key}, or -1. Stops at EMPTY, walks past tombstones. */
    private int indexOf(K key) {
        int index = ChainingHashTable.bucket(key, slots.length);
        while (slots[index] != null) {
            if (isLive(index) && slotAt(index).key.equals(key)) {
                return index;
            }
            index = (index + 1) % slots.length;
        }
        return -1;
    }

    /** Re-inserts the live entries (old slots in order 0..cap-1) into an all-EMPTY array. */
    private void rebuild(int newCapacity) {
        Object[] old = slots;
        slots = new Object[newCapacity];
        tombstones = 0;
        for (Object slot : old) {
            if (slot != null && slot != TOMBSTONE) {
                @SuppressWarnings("unchecked") // only Slot<K, V> or markers are stored
                Slot<K, V> live = (Slot<K, V>) slot;
                storeInFirstEmpty(live.key, live.value);
            }
        }
    }

    /** Stores a key known to be absent in the first EMPTY slot of its probe sequence. */
    private void storeInFirstEmpty(K key, V value) {
        int index = ChainingHashTable.bucket(key, slots.length);
        while (slots[index] != null) {
            index = (index + 1) % slots.length;
        }
        slots[index] = new Slot<>(key, value);
    }

    private boolean isLive(int index) {
        return slots[index] != null && slots[index] != TOMBSTONE;
    }

    @SuppressWarnings("unchecked") // callers check isLive first
    private Slot<K, V> slotAt(int index) {
        return (Slot<K, V>) slots[index];
    }
}
