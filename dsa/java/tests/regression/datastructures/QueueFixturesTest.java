package regression.datastructures;

import datastructures.queue.CircularQueue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays the operation scripts in {@code datastructures/queue.json} against
 * {@link CircularQueue}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class QueueFixturesTest {

    @TestFactory
    Stream<DynamicTest> circularQueueScripts() {
        return Fixtures.scriptTests("datastructures/queue.json", () -> {
            CircularQueue<Integer> q = new CircularQueue<>();
            return Map.of(
                    "enqueue", op -> { q.enqueue(op.get(1).asInt()); return null; },
                    "dequeue", op -> q.dequeue(),
                    "peek", op -> q.peek(),
                    "size", op -> q.size(),
                    "is_empty", op -> q.isEmpty());
        });
    }
}
