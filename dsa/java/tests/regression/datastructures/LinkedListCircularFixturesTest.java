package regression.datastructures;

import datastructures.linkedlist.CircularLinkedList;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/linkedlist.json} key {@code circular} against
 * {@link CircularLinkedList}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LinkedListCircularFixturesTest {

    @TestFactory
    Stream<DynamicTest> circularLinkedListScripts() {
        return DsFixtureScripts.scripts("linkedlist", "circular", args -> {
            CircularLinkedList<Integer> l = new CircularLinkedList<>();
            return Map.ofEntries(
                    Map.entry("push_front", op -> { l.pushFront(op.get(1).asInt()); return null; }),
                    Map.entry("push_back", op -> { l.pushBack(op.get(1).asInt()); return null; }),
                    Map.entry("pop_front", op -> l.popFront()),
                    Map.entry("peek_front", op -> l.peekFront()),
                    Map.entry("peek_back", op -> l.peekBack()),
                    Map.entry("rotate", op -> { l.rotate(op.get(1).asInt()); return null; }),
                    Map.entry("cycle", op -> l.cycle(op.get(1).asInt())),
                    Map.entry("find", op -> l.find(op.get(1).asInt())),
                    Map.entry("remove", op -> l.remove(op.get(1).asInt())),
                    Map.entry("josephus", op -> l.josephus(op.get(1).asInt())),
                    Map.entry("size", op -> l.size()),
                    Map.entry("to_list", op -> l.toList()));
        });
    }
}
