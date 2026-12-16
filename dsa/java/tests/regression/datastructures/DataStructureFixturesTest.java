package regression.datastructures;

import com.fasterxml.jackson.databind.JsonNode;
import datastructures.array.DynamicArray;
import datastructures.binarysearchtree.BinarySearchTree;
import datastructures.linkedlist.SinglyLinkedList;
import datastructures.queue.CircularQueue;
import datastructures.stack.ArrayStack;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Replays the shared operation-script fixtures for every data structure. Each case gets a
 * fresh object; JSON op names (snake_case) are mapped to the Java methods (camelCase).
 */
@Tag("regression")
class DataStructureFixturesTest {

    /** One dynamic test per case in {@code <fixture>.json}, each with fresh operations. */
    private static Stream<DynamicTest> scripts(String fixture,
                                               Supplier<Map<String, Function<JsonNode, Object>>> freshOps) {
        JsonNode cases = Fixtures.load(fixture).get("cases");
        return StreamSupport.stream(cases.spliterator(), false)
                .map(c -> DynamicTest.dynamicTest(fixture + ": " + c.get("name").asText(),
                        () -> Fixtures.runScript(c, freshOps.get())));
    }

    @TestFactory
    Stream<DynamicTest> array() {
        return scripts("array", () -> {
            DynamicArray<Integer> a = new DynamicArray<>();
            return Map.of(
                    "push", op -> { a.push(op.get(1).asInt()); return null; },
                    "get", op -> a.get(op.get(1).asInt()),
                    "set", op -> { a.set(op.get(1).asInt(), op.get(2).asInt()); return null; },
                    "insert", op -> { a.insert(op.get(1).asInt(), op.get(2).asInt()); return null; },
                    "remove", op -> a.remove(op.get(1).asInt()),
                    "index_of", op -> a.indexOf(op.get(1).asInt()),
                    "size", op -> a.size(),
                    "capacity", op -> a.capacity(),
                    "to_list", op -> a.toList());
        });
    }

    @TestFactory
    Stream<DynamicTest> linkedList() {
        return scripts("linkedlist", () -> {
            SinglyLinkedList<Integer> l = new SinglyLinkedList<>();
            return Map.of(
                    "push_front", op -> { l.pushFront(op.get(1).asInt()); return null; },
                    "push_back", op -> { l.pushBack(op.get(1).asInt()); return null; },
                    "pop_front", op -> l.popFront(),
                    "pop_back", op -> l.popBack(),
                    "peek_front", op -> l.peekFront(),
                    "find", op -> l.find(op.get(1).asInt()),
                    "remove", op -> l.remove(op.get(1).asInt()),
                    "reverse", op -> { l.reverse(); return null; },
                    "size", op -> l.size(),
                    "to_list", op -> l.toList());
        });
    }

    @TestFactory
    Stream<DynamicTest> stack() {
        return scripts("stack", () -> {
            ArrayStack<Integer> s = new ArrayStack<>();
            return Map.of(
                    "push", op -> { s.push(op.get(1).asInt()); return null; },
                    "pop", op -> s.pop(),
                    "peek", op -> s.peek(),
                    "size", op -> s.size(),
                    "is_empty", op -> s.isEmpty());
        });
    }

    @TestFactory
    Stream<DynamicTest> queue() {
        return scripts("queue", () -> {
            CircularQueue<Integer> q = new CircularQueue<>();
            return Map.of(
                    "enqueue", op -> { q.enqueue(op.get(1).asInt()); return null; },
                    "dequeue", op -> q.dequeue(),
                    "peek", op -> q.peek(),
                    "size", op -> q.size(),
                    "is_empty", op -> q.isEmpty());
        });
    }

    @TestFactory
    Stream<DynamicTest> binarySearchTree() {
        return scripts("binarysearchtree", () -> {
            BinarySearchTree<Integer> t = new BinarySearchTree<>();
            return Map.of(
                    "insert", op -> t.insert(op.get(1).asInt()),
                    "contains", op -> t.contains(op.get(1).asInt()),
                    "remove", op -> t.remove(op.get(1).asInt()),
                    "min", op -> t.min(),
                    "max", op -> t.max(),
                    "height", op -> t.height(),
                    "size", op -> t.size(),
                    "inorder", op -> t.inorder(),
                    "preorder", op -> t.preorder());
        });
    }
}
