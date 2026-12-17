package datastructures.stack;

import java.util.Arrays;
import java.util.NoSuchElementException;

/**
 * A last-in, first-out stack backed by a growable array.
 *
 * <p>The top of the stack is the <em>end</em> of the array, so push and pop never shift
 * elements. (Putting the top at index 0 would make every push O(n).)
 *
 * <p>Invariants: slots {@code [0, size)} hold the elements bottom to top; the top is
 * {@code items[size - 1]}; slots from {@code size} on are {@code null}.
 *
 * <p>Complexity: push amortised O(1) (doubling, see the array lesson); pop, peek, size,
 * isEmpty O(1). Space O(n).
 *
 * <p>Named {@code ArrayStack} to avoid confusion with the legacy {@link java.util.Stack}; in
 * production Java code use {@link java.util.ArrayDeque} as a stack.
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class ArrayStack<T> {

    private static final int INITIAL_CAPACITY = 4;

    private Object[] items = new Object[INITIAL_CAPACITY];
    private int size;

    /** Creates an empty stack. */
    public ArrayStack() {
    }

    /**
     * Puts {@code value} on top. Amortised O(1).
     *
     * @param value the element to push
     */
    public void push(T value) {
        if (size == items.length) {
            items = Arrays.copyOf(items, items.length * 2);
        }
        items[size++] = value;
    }

    /**
     * Removes and returns the top element. O(1).
     *
     * @return the former top
     * @throws NoSuchElementException if the stack is empty
     */
    public T pop() {
        T top = peek();
        items[--size] = null; // drop the reference so it can be garbage collected
        return top;
    }

    /**
     * Returns the top element without removing it. O(1).
     *
     * @return the top
     * @throws NoSuchElementException if the stack is empty
     */
    @SuppressWarnings("unchecked") // only T values are ever stored
    public T peek() {
        if (size == 0) {
            throw new NoSuchElementException("stack is empty");
        }
        return (T) items[size - 1];
    }

    /**
     * Number of elements.
     *
     * @return the size
     */
    public int size() {
        return size;
    }

    /**
     * Whether the stack has no elements.
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return size == 0;
    }
}
