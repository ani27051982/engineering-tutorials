package datastructures.string;

import java.util.Arrays;
import java.util.Objects;

/**
 * A mutable character buffer with an explicit, growing capacity: a teaching version of
 * {@link java.lang.StringBuilder}.
 *
 * <p>Why it exists: Java strings are immutable, so {@code s = s + piece} in a loop copies the
 * whole string every time, O(n²) in total. A builder keeps spare room at the end of a
 * {@code char[]}, so appending usually just writes into it.
 *
 * <p>Capacity starts at 16. When {@code length + k} would exceed it (for {@link #append} AND
 * {@link #insert}), the capacity doubles, repeatedly if needed, until the text fits; doubling
 * makes appends amortised O(k). It never shrinks, not even on {@link #clear}.
 *
 * <p>Invariants: {@code 0 <= length <= buffer.length}; the text is {@code buffer[0..length)}.
 *
 * <p>Complexity: append amortised O(k) for a k-character string; insert, delete O(n) (the tail
 * shifts); charAt, length, capacity, clear O(1); reverse, toString O(n). Space O(capacity).
 *
 * @author Animesh Kumar Dubey
 */
public final class TextBuilder {

    private static final int INITIAL_CAPACITY = 16;

    private char[] buffer = new char[INITIAL_CAPACITY];
    private int length;

    /** Creates an empty builder with capacity 16. */
    public TextBuilder() {
    }

    /**
     * Adds {@code text} at the end. Amortised O(k).
     *
     * @param text the characters to add
     */
    public void append(String text) {
        ensureCapacity(length + text.length());
        text.getChars(0, text.length(), buffer, length);
        length += text.length();
    }

    /**
     * Inserts {@code text} before position {@code index}; {@code index == length} appends.
     * Grows first if needed (forgetting that here overflows the buffer). O(n + k).
     *
     * @param index where the text starts afterwards
     * @param text  the characters to insert
     * @throws IndexOutOfBoundsException unless {@code 0 <= index <= length}
     */
    public void insert(int index, String text) {
        Objects.checkIndex(index, length + 1);
        int k = text.length();
        ensureCapacity(length + k);
        System.arraycopy(buffer, index, buffer, index + k, length - index); // open a gap
        text.getChars(0, k, buffer, index);
        length += k;
    }

    /**
     * Removes the characters in the half-open range {@code [start, end)}. O(n).
     *
     * @param start first index removed
     * @param end   first index kept after the gap
     * @throws IndexOutOfBoundsException unless {@code 0 <= start <= end <= length}
     */
    public void delete(int start, int end) {
        Objects.checkFromToIndex(start, end, length);
        System.arraycopy(buffer, end, buffer, start, length - end); // close the gap
        length -= end - start;
    }

    /**
     * The character at {@code index}. O(1).
     *
     * @param index 0-based position
     * @return the character
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < length}
     */
    public char charAt(int index) {
        Objects.checkIndex(index, length);
        return buffer[index];
    }

    /** Reverses the text in place with two pointers moving inwards. O(n). */
    public void reverse() {
        for (int i = 0, j = length - 1; i < j; i++, j--) {
            char tmp = buffer[i];
            buffer[i] = buffer[j];
            buffer[j] = tmp;
        }
    }

    /** Empties the text; the capacity is kept for reuse. O(1). */
    public void clear() {
        length = 0;
    }

    /**
     * Number of characters. O(1).
     *
     * @return the length
     */
    public int length() {
        return length;
    }

    /**
     * Size of the buffer; exposed so tests can observe growth. O(1).
     *
     * @return the capacity
     */
    public int capacity() {
        return buffer.length;
    }

    /**
     * The text as an immutable string. O(n).
     *
     * @return a new string
     */
    @Override
    public String toString() {
        return new String(buffer, 0, length);
    }

    /** Doubles the capacity until {@code needed} characters fit. */
    private void ensureCapacity(int needed) {
        int capacity = buffer.length;
        while (capacity < needed) {
            capacity *= 2;
        }
        if (capacity != buffer.length) {
            buffer = Arrays.copyOf(buffer, capacity);
        }
    }
}
