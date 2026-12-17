package unit.behavioral.observer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.observer.EventBus;
import behavioral.observer.Subscriber;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for EventBus.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EventBusTest {

    private final EventBus<String> bus = new EventBus<>();
    private final List<String> log = new ArrayList<>();

    private Subscriber<String> recorder(String name) {
        return (topic, event) -> log.add(name + ":" + event);
    }

    @Test
    void deliversInSubscriptionOrder() {
        bus.subscribe(recorder("a"), "t");
        bus.subscribe(recorder("b"), "t");
        assertEquals(2, bus.publish("t", "m"));
        assertEquals(List.of("a:m", "b:m"), log);
    }

    @Test
    void duplicateSubscribeIsIgnored() {
        Subscriber<String> a = recorder("a");
        assertTrue(bus.subscribe(a, "t"));
        assertFalse(bus.subscribe(a, "t"));
        bus.publish("t", "m");
        assertEquals(List.of("a:m"), log);
    }

    @Test
    void unsubscribeStopsDeliveryAndUnknownIsNoOp() {
        Subscriber<String> a = recorder("a");
        bus.subscribe(a, "t");
        assertFalse(bus.unsubscribe(recorder("ghost"), "t"));
        assertFalse(bus.unsubscribe(a, "other-topic"));
        assertTrue(bus.unsubscribe(a, "t"));
        bus.publish("t", "m");
        assertTrue(log.isEmpty());
    }

    @Test
    void topicsAreIsolated() {
        bus.subscribe(recorder("a"), "x");
        assertEquals(0, bus.publish("y", "m"));
        assertTrue(log.isEmpty());
        assertEquals(1, bus.subscriberCount("x"));
        assertEquals(0, bus.subscriberCount("y"));
    }

    @Test
    void worksWithAnyEventType() {
        EventBus<Integer> numbers = new EventBus<>();
        List<Integer> got = new ArrayList<>();
        numbers.subscribe((topic, n) -> got.add(n * 2), "n");
        numbers.publish("n", 21);
        assertEquals(List.of(42), got);
    }
}
