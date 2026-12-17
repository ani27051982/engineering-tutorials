package regression.datastructures;

import datastructures.linkedlist.SinglyLinkedList;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays the operation scripts in {@code datastructures/linkedlist.json}
 * against {@link SinglyLinkedList}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LinkedListFixturesTest {

    @TestFactory
    Stream<DynamicTest> singlyLinkedListScripts() {
        return Fixtures.scriptTests("datastructures/linkedlist.json", () -> {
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
}
