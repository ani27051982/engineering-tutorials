package regression.datastructures;

import datastructures.heap.MaxHeap;
import datastructures.heap.MinHeap;
import datastructures.heap.StablePriorityQueue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/heap.json}: {@code minheap} against {@link MinHeap},
 * {@code maxheap} against {@link MaxHeap}, {@code priorityqueue} against
 * {@link StablePriorityQueue}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class HeapFixturesTest {

    @TestFactory
    Stream<DynamicTest> minHeapScripts() {
        return DsFixtureScripts.scripts("heap", "minheap", args -> {
            MinHeap<Integer> h = new MinHeap<>();
            return Map.of(
                    "push", op -> { h.push(op.get(1).asInt()); return null; },
                    "pop", op -> h.pop(),
                    "peek", op -> h.peek(),
                    "heapify", op -> { h.heapify(Fixtures.ints(op.get(1))); return null; },
                    "drain", op -> h.drain(),
                    "size", op -> h.size(),
                    "is_empty", op -> h.isEmpty());
        });
    }

    @TestFactory
    Stream<DynamicTest> maxHeapScripts() {
        return DsFixtureScripts.scripts("heap", "maxheap", args -> {
            MaxHeap<Integer> h = new MaxHeap<>();
            return Map.of(
                    "push", op -> { h.push(op.get(1).asInt()); return null; },
                    "pop", op -> h.pop(),
                    "peek", op -> h.peek(),
                    "heapify", op -> { h.heapify(Fixtures.ints(op.get(1))); return null; },
                    "drain", op -> h.drain(),
                    "size", op -> h.size(),
                    "is_empty", op -> h.isEmpty());
        });
    }

    @TestFactory
    Stream<DynamicTest> priorityQueueScripts() {
        return DsFixtureScripts.scripts("heap", "priorityqueue", args -> {
            StablePriorityQueue<String> q = new StablePriorityQueue<>();
            return Map.of(
                    "push", op -> { q.push(op.get(1).asInt(), op.get(2).asText()); return null; },
                    "pop", op -> pair(q.pop()),
                    "peek", op -> pair(q.peek()),
                    "drain", op -> q.drain().stream().map(HeapFixturesTest::pair).toList(),
                    "size", op -> q.size(),
                    "is_empty", op -> q.isEmpty());
        });
    }

    private static List<Object> pair(StablePriorityQueue.Item<String> item) {
        return List.of(item.priority(), item.value());
    }
}
