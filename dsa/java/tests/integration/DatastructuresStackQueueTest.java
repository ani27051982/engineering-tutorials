package integration;

import datastructures.queue.CircularQueue;
import datastructures.stack.ArrayStack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stack and queue used together, plus the classic stack use case.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresStackQueueTest {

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
    @DisplayName("checking balanced brackets: the classic stack use case")
    void balancedBrackets() {
        assertTrue(isBalanced("{[()()]}"));
        assertTrue(isBalanced(""));
        assertFalse(isBalanced("(]"));
        assertFalse(isBalanced("(("));
        assertFalse(isBalanced("())"));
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
