package regression.datastructures;

import datastructures.queue.CircularDeque;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/queue.json} key {@code deque} against {@link
 * CircularDeque}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class QueueDequeFixturesTest {

    @TestFactory
    Stream<DynamicTest> dequeScripts() {
        return DsFixtureScripts.scripts("queue", "deque", args -> {
            CircularDeque<Integer> d = new CircularDeque<>();
            return Map.ofEntries(
                    Map.entry("push_front", op -> { d.pushFront(op.get(1).asInt()); return null; }),
                    Map.entry("push_back", op -> { d.pushBack(op.get(1).asInt()); return null; }),
                    Map.entry("pop_front", op -> d.popFront()),
                    Map.entry("pop_back", op -> d.popBack()),
                    Map.entry("peek_front", op -> d.peekFront()),
                    Map.entry("peek_back", op -> d.peekBack()),
                    Map.entry("get", op -> d.get(op.get(1).asInt())),
                    Map.entry("size", op -> d.size()),
                    Map.entry("is_empty", op -> d.isEmpty()),
                    Map.entry("capacity", op -> d.capacity()),
                    Map.entry("to_list", op -> d.toList()));
        });
    }
}
