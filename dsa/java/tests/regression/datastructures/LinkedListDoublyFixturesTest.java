package regression.datastructures;

import datastructures.linkedlist.DoublyLinkedList;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/linkedlist.json} key {@code doubly} against
 * {@link DoublyLinkedList}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LinkedListDoublyFixturesTest {

    @TestFactory
    Stream<DynamicTest> doublyLinkedListScripts() {
        return DsFixtureScripts.scripts("linkedlist", "doubly", args -> {
            DoublyLinkedList<Integer> l = new DoublyLinkedList<>();
            return Map.ofEntries(
                    Map.entry("push_front", op -> { l.pushFront(op.get(1).asInt()); return null; }),
                    Map.entry("push_back", op -> { l.pushBack(op.get(1).asInt()); return null; }),
                    Map.entry("pop_front", op -> l.popFront()),
                    Map.entry("pop_back", op -> l.popBack()),
                    Map.entry("peek_front", op -> l.peekFront()),
                    Map.entry("peek_back", op -> l.peekBack()),
                    Map.entry("get", op -> l.get(op.get(1).asInt())),
                    Map.entry("insert", op -> { l.insert(op.get(1).asInt(), op.get(2).asInt()); return null; }),
                    Map.entry("remove_at", op -> l.removeAt(op.get(1).asInt())),
                    Map.entry("find", op -> l.find(op.get(1).asInt())),
                    Map.entry("remove", op -> l.remove(op.get(1).asInt())),
                    Map.entry("reverse", op -> { l.reverse(); return null; }),
                    Map.entry("size", op -> l.size()),
                    Map.entry("to_list", op -> l.toList()),
                    Map.entry("to_list_reverse", op -> l.toListReverse()));
        });
    }
}
