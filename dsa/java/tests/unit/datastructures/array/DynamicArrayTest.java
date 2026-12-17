package unit.datastructures.array;

import datastructures.array.DynamicArray;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link DynamicArray}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DynamicArrayTest {

    private static DynamicArray<Integer> of(int... values) {
        DynamicArray<Integer> a = new DynamicArray<>();
        for (int v : values) {
            a.push(v);
        }
        return a;
    }

    @Test
    @DisplayName("a new array is empty with capacity 4")
    void newArrayIsEmpty() {
        DynamicArray<Integer> a = new DynamicArray<>();
        assertEquals(0, a.size());
        assertEquals(4, a.capacity());
        assertEquals(List.of(), a.toList());
    }

    @Test
    @DisplayName("capacity doubles exactly when the array is full")
    void capacityDoublesWhenFull() {
        DynamicArray<Integer> a = of(1, 2, 3, 4);
        assertEquals(4, a.capacity(), "four elements fit without growing");
        a.push(5);
        assertEquals(8, a.capacity());
        for (int i = 6; i <= 9; i++) {
            a.push(i);
        }
        assertEquals(16, a.capacity());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9), a.toList());
    }

    @Test
    @DisplayName("capacity never shrinks after removals")
    void capacityNeverShrinks() {
        DynamicArray<Integer> a = of(1, 2, 3, 4, 5);
        while (a.size() > 0) {
            a.remove(0);
        }
        assertEquals(8, a.capacity());
    }

    @Test
    void getAndSet() {
        DynamicArray<String> a = new DynamicArray<>();
        a.push("a");
        a.push("b");
        a.set(1, "B");
        assertEquals("a", a.get(0));
        assertEquals("B", a.get(1));
    }

    @Test
    @DisplayName("insert accepts 0..size and shifts later elements")
    void insertShifts() {
        DynamicArray<Integer> a = of(1, 3);
        a.insert(0, 0);
        a.insert(2, 2);
        a.insert(4, 4); // index == size appends
        assertEquals(List.of(0, 1, 2, 3, 4), a.toList());
    }

    @Test
    void removeReturnsElementAndShifts() {
        DynamicArray<Integer> a = of(10, 20, 30);
        assertEquals(20, a.remove(1));
        assertEquals(List.of(10, 30), a.toList());
        assertEquals(2, a.size());
    }

    @Test
    void indexOfFindsFirstMatchOrMinusOne() {
        DynamicArray<Integer> a = of(5, 7, 5);
        assertEquals(0, a.indexOf(5));
        assertEquals(1, a.indexOf(7));
        assertEquals(-1, a.indexOf(42));
    }

    @Test
    void nullElementsAreAllowed() {
        DynamicArray<String> a = new DynamicArray<>();
        a.push(null);
        assertNull(a.get(0));
        assertEquals(0, a.indexOf(null));
    }

    @Test
    @DisplayName("out-of-range indices throw IndexOutOfBoundsException")
    void outOfRangeThrows() {
        DynamicArray<Integer> a = of(1, 2);
        assertThrows(IndexOutOfBoundsException.class, () -> a.get(2));
        assertThrows(IndexOutOfBoundsException.class, () -> a.get(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> a.set(2, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> a.remove(2));
        assertThrows(IndexOutOfBoundsException.class, () -> a.insert(3, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> a.insert(-1, 0));
        assertEquals(List.of(1, 2), a.toList(), "failed operations leave the array unchanged");
    }

    @Test
    void toListIsACopy() {
        DynamicArray<Integer> a = of(1);
        List<Integer> copy = a.toList();
        copy.add(99);
        assertEquals(1, a.size());
    }
}
