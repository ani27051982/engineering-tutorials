package datastructures.string;

import java.util.Arrays;
import java.util.List;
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
 * makes appends amortised O(k). Only the last step is shorter: a capacity stops at
 * {@link #MAX_CAPACITY}. It never shrinks, not even on {@link #clear}.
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

    /** The largest capacity. Some JVMs cannot allocate an array of {@code Integer.MAX_VALUE} elements. */
    public static final int MAX_CAPACITY = Integer.MAX_VALUE - 8;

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
        ensureCapacity((long) length + text.length());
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
        ensureCapacity((long) length + k);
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

    /**
     * The growth rule: {@code current} doubled until {@code needed} characters fit, but never more
     * than {@link #MAX_CAPACITY}. A function of its own so that its behaviour near the limit can be
     * tested without a buffer of 2 GB. O(log(needed / current)).
     *
     * @param current the capacity now, at least 1
     * @param needed  the characters that must fit; a {@code long}, because length + k can pass the ints
     * @return the new capacity, {@code current} itself if that is enough
     * @throws OutOfMemoryError if no array can hold {@code needed} characters
     */
    public static int newCapacity(int current, long needed) {
        if (needed > MAX_CAPACITY) {
            throw new OutOfMemoryError("a builder holds at most " + MAX_CAPACITY + " characters, not " + needed);
        }
        long capacity = current; // long: as an int, 2^30 doubled twice is 0, and then the loop never ends
        while (capacity < needed) {
            capacity *= 2;
        }
        return (int) Math.min(capacity, MAX_CAPACITY);
    }

    /** Makes room for {@code needed} characters (see {@link #newCapacity}). */
    private void ensureCapacity(long needed) {
        int capacity = newCapacity(buffer.length, needed);
        if (capacity != buffer.length) {
            buffer = Arrays.copyOf(buffer, capacity);
        }
    }

    /**
     * Demo of the strings lesson: the growable {@link TextBuilder} (append, insert, delete,
     * reverse, capacity growth) and the {@link StringFunctions} exercises (reverse words,
     * anagrams, run-length encoding, longest common prefix). Ends with an edge case and a caught
     * error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.string.TextBuilder}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Text builder ==");
        TextBuilder b = new TextBuilder();
        b.append("world");
        b.insert(0, "hello ");
        System.out.println("append \"world\", insert(0, \"hello \") -> \"" + b + "\" (length " + b.length() + ", capacity " + b.capacity() + ")");
        // Appending past the capacity doubles the buffer, like DynamicArray.
        b.append(", and goodbye");
        System.out.println("append \", and goodbye\" -> \"" + b + "\" (length " + b.length() + ", capacity " + b.capacity() + ")");
        b.delete(5, 11);
        System.out.println("delete(5, 11) -> \"" + b + "\" (end is exclusive)");
        System.out.println("charAt(0) -> '" + b.charAt(0) + "'");
        b.reverse();
        System.out.println("reverse -> \"" + b + "\"");
        b.clear();
        System.out.println("clear -> \"" + b + "\" (length " + b.length() + ", capacity kept " + b.capacity() + ")");
        try {
            b.charAt(0);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("charAt(0) on an empty builder -> error: " + e.getMessage());
        }

        System.out.println("== String functions ==");
        System.out.println("reverseWords(\"  the sky  is blue \") -> \"" + StringFunctions.reverseWords("  the sky  is blue ") + "\"");
        System.out.println("isAnagram(\"listen\", \"silent\") -> " + StringFunctions.isAnagram("listen", "silent"));
        System.out.println("isAnagram(\"rat\", \"car\") -> " + StringFunctions.isAnagram("rat", "car"));
        System.out.println("rleEncode(\"aaabcc\") -> \"" + StringFunctions.rleEncode("aaabcc") + "\"");
        System.out.println("rleDecode(\"12a2b\") -> \"" + StringFunctions.rleDecode("12a2b") + "\" (counts can have several digits)");
        System.out.println("longestCommonPrefix([flower, flow, flight]) -> \"" + StringFunctions.longestCommonPrefix(List.of("flower", "flow", "flight")) + "\"");
        // Edge case: no common prefix at all.
        System.out.println("longestCommonPrefix([dog, car]) -> \"" + StringFunctions.longestCommonPrefix(List.of("dog", "car")) + "\"");
        try {
            StringFunctions.rleDecode("a3");
        } catch (IllegalArgumentException e) {
            System.out.println("rleDecode(\"a3\") -> error: " + e.getMessage());
        }
    }
}
