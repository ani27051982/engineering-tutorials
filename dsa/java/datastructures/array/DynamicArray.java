package datastructures.array;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * A growable array, the idea behind {@link java.util.ArrayList}.
 *
 * <p>Elements live in a plain backing array. When it is full, the array is replaced by one
 * twice as large and the elements are copied across. Doubling (rather than growing by a fixed
 * step) is what makes {@link #push} amortised O(1): the copies cost 4 + 8 + 16 + ... &lt; 2n in
 * total over n pushes.
 *
 * <p>Invariants:
 * <ul>
 *   <li>{@code 0 <= size <= items.length}; slots {@code [0, size)} hold the elements in order.</li>
 *   <li>Slots {@code [size, items.length)} are {@code null}, so removed elements can be
 *       garbage collected.</li>
 *   <li>The capacity starts at {@value #INITIAL_CAPACITY}, doubles when full and never shrinks.</li>
 * </ul>
 *
 * <p>Complexity: get/set O(1); push amortised O(1); insert/remove O(n) because later elements
 * shift; indexOf O(n). Space O(capacity).
 *
 * @param <T> element type; {@code null} elements are allowed
 *
 * @author Animesh Kumar Dubey
 */
public final class DynamicArray<T> {

    /** Capacity of a new, empty array. */
    public static final int INITIAL_CAPACITY = 4;

    // Object[] rather than T[]: Java cannot create a generic array, so we cast on the way out.
    private Object[] items = new Object[INITIAL_CAPACITY];
    private int size;

    /** Creates an empty array with capacity {@value #INITIAL_CAPACITY}. */
    public DynamicArray() {
    }

    /**
     * Appends {@code value} at the end. Amortised O(1).
     *
     * @param value the element to append
     */
    public void push(T value) {
        ensureRoomForOneMore();
        items[size++] = value;
    }

    /**
     * Returns the element at {@code index}. O(1).
     *
     * @param index position in {@code [0, size)}
     * @return the element stored there
     * @throws IndexOutOfBoundsException if {@code index} is outside {@code [0, size)}
     */
    public T get(int index) {
        Objects.checkIndex(index, size);
        return elementAt(index);
    }

    /**
     * Replaces the element at {@code index}. O(1).
     *
     * @param index position in {@code [0, size)}
     * @param value the new element
     * @throws IndexOutOfBoundsException if {@code index} is outside {@code [0, size)}
     */
    public void set(int index, T value) {
        Objects.checkIndex(index, size);
        items[index] = value;
    }

    /**
     * Inserts {@code value} so that it ends up at {@code index}, shifting later elements right.
     * {@code index == size} appends. O(n).
     *
     * @param index position in {@code [0, size]} (note the closed upper bound)
     * @param value the element to insert
     * @throws IndexOutOfBoundsException if {@code index} is outside {@code [0, size]}
     */
    public void insert(int index, T value) {
        // Validate before growing so a failed insert leaves capacity untouched.
        Objects.checkIndex(index, size + 1);
        ensureRoomForOneMore();
        System.arraycopy(items, index, items, index + 1, size - index);
        items[index] = value;
        size++;
    }

    /**
     * Removes the element at {@code index}, shifting later elements left. O(n).
     *
     * @param index position in {@code [0, size)}
     * @return the removed element
     * @throws IndexOutOfBoundsException if {@code index} is outside {@code [0, size)}
     */
    public T remove(int index) {
        Objects.checkIndex(index, size);
        T removed = elementAt(index);
        System.arraycopy(items, index + 1, items, index, size - index - 1);
        // Clear the now-unused last slot so the array does not keep a stale reference alive.
        items[--size] = null;
        return removed;
    }

    /**
     * Returns the index of the first element equal to {@code value}, or -1. O(n).
     *
     * @param value the element to look for (compared with {@link Objects#equals})
     * @return the first matching index, or -1 if absent
     */
    public int indexOf(T value) {
        for (int i = 0; i < size; i++) {
            if (Objects.equals(items[i], value)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Number of elements stored.
     *
     * @return the size
     */
    public int size() {
        return size;
    }

    /**
     * Length of the backing array (always {@code >= size}).
     *
     * @return the capacity
     */
    public int capacity() {
        return items.length;
    }

    /**
     * Copies the elements, in order, into a new list. O(n).
     *
     * @return a new mutable list; changing it does not change this array
     */
    public List<T> toList() {
        List<T> out = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            out.add(elementAt(i));
        }
        return out;
    }

    @Override
    public String toString() {
        return toList().toString();
    }

    private void ensureRoomForOneMore() {
        if (size == items.length) {
            items = Arrays.copyOf(items, items.length * 2);
        }
    }

    // Safe: only values of type T are ever stored in items.
    @SuppressWarnings("unchecked")
    private T elementAt(int index) {
        return (T) items[index];
    }

    /**
     * Demo of the dynamic array: pushes past the initial capacity to show the doubling, then
     * get, set, insert, remove and indexOf, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.array.DynamicArray}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Dynamic array ==");
        DynamicArray<Integer> a = new DynamicArray<>();
        System.out.println("new array -> " + a + " (size " + a.size() + ", capacity " + a.capacity() + ")");
        // The fifth push finds the 4 slots full, so the backing array doubles to 8.
        for (int v = 10; v <= 50; v += 10) {
            a.push(v);
        }
        System.out.println("push 10, 20, 30, 40, 50 -> " + a + " (size " + a.size() + ", capacity " + a.capacity() + ")");
        System.out.println("get(2) -> " + a.get(2));
        a.set(0, 5);
        System.out.println("set(0, 5) -> " + a);
        // insert shifts every later element one slot right: O(n).
        a.insert(1, 15);
        System.out.println("insert(1, 15) -> " + a);
        System.out.println("remove(3) -> " + a.remove(3) + ", now " + a);
        System.out.println("indexOf(40) -> " + a.indexOf(40));
        System.out.println("indexOf(99) -> " + a.indexOf(99) + " (not found)");
        // Edge case: index == size is a valid insert position (it appends), but not a valid get.
        a.insert(a.size(), 60);
        System.out.println("insert(size, 60) appends -> " + a + " (size " + a.size() + ", capacity " + a.capacity() + ")");
        try {
            a.get(99);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("get(99) -> error: " + e.getMessage());
        }
    }
}
