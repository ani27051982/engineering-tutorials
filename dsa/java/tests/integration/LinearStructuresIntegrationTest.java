package integration;

import algorithms.sorting.Sorting;
import datastructures.array.DynamicArray;
import datastructures.linkedlist.SinglyLinkedList;
import datastructures.queue.CircularQueue;
import datastructures.stack.ArrayStack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stack, queue, linked list and dynamic array used together. */
@Tag("integration")
class LinearStructuresIntegrationTest {

    @Test
    @DisplayName("draining a queue into a stack and back reverses it")
    void reverseQueueWithStack() {
        CircularQueue<Integer> queue = new CircularQueue<>();
        for (int i = 1; i <= 10; i++) {
            queue.enqueue(i);
        }
        ArrayStack<Integer> stack = new ArrayStack<>();
        while (!queue.isEmpty()) {
            stack.push(queue.dequeue());
        }
        while (!stack.isEmpty()) {
            queue.enqueue(stack.pop());
        }
        List<Integer> out = new ArrayList<>();
        while (!queue.isEmpty()) {
            out.add(queue.dequeue());
        }
        assertEquals(List.of(10, 9, 8, 7, 6, 5, 4, 3, 2, 1), out);
    }

    @Test
    @DisplayName("linked list -> dynamic array -> merge sort round trip keeps every element")
    void linkedListToArrayToSortedList() {
        Random random = new Random(5);
        SinglyLinkedList<Integer> list = new SinglyLinkedList<>();
        List<Integer> reference = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            int v = random.nextInt(100);
            if (random.nextBoolean()) {
                list.pushFront(v);
                reference.add(0, v);
            } else {
                list.pushBack(v);
                reference.add(v);
            }
        }
        DynamicArray<Integer> array = new DynamicArray<>();
        while (!list.isEmpty()) {
            array.push(list.popFront());
        }
        assertEquals(reference, array.toList(), "order survives the list -> array move");

        List<Integer> sorted = Sorting.mergeSort(array.toList());
        Collections.sort(reference);
        assertEquals(reference, sorted);

        // ...and back into a linked list, which must hold the same sorted sequence.
        SinglyLinkedList<Integer> back = new SinglyLinkedList<>();
        sorted.forEach(back::pushBack);
        assertEquals(sorted, back.toList());
        assertTrue(list.isEmpty());
    }

    @Test
    @DisplayName("checking balanced brackets: the classic stack use case")
    void balancedBrackets() {
        assertTrue(isBalanced("{[()()]}"));
        assertTrue(isBalanced(""));
        assertEquals(false, isBalanced("(]"));
        assertEquals(false, isBalanced("(("));
        assertEquals(false, isBalanced("())"));
    }

    private static boolean isBalanced(String text) {
        ArrayStack<Character> open = new ArrayStack<>();
        for (char c : text.toCharArray()) {
            switch (c) {
                case '(', '[', '{' -> open.push(c);
                case ')', ']', '}' -> {
                    char expected = c == ')' ? '(' : c == ']' ? '[' : '{';
                    if (open.isEmpty() || open.pop() != expected) {
                        return false;
                    }
                }
                default -> { }
            }
        }
        return open.isEmpty();
    }
}
