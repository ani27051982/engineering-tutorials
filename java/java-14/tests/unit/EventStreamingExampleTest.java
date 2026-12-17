package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java14.jfrstreaming.EventStreamingExample;
import com.tutorials.java14.jfrstreaming.EventStreamingExample.Order;
import java.time.Duration;
import java.util.List;
import jdk.jfr.EventType;
import jdk.jfr.Name;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for JFR event streaming. Each streaming test starts a real (in-process) recording,
 * so it takes about one JFR flush period (around a second).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EventStreamingExampleTest {

    /** Every committed event reaches the consumer, in commit order. */
    @Test
    void eventsArriveInOrder() {
        List<String> seen = EventStreamingExample.streamOrders(
                List.of(new Order("A", 1), new Order("B", 2), new Order("C", 3)), Duration.ofSeconds(30));
        assertEquals(List.of("A=1", "B=2", "C=3"), seen);
    }

    /** An empty batch still completes (the marker event arrives) with nothing collected. */
    @Test
    void emptyBatch() {
        assertEquals(List.of(), EventStreamingExample.streamOrders(List.of(), Duration.ofSeconds(30)));
    }

    /** total() sums the amounts. */
    @Test
    void total() {
        assertEquals(6, EventStreamingExample.total(List.of("A=1", "B=2", "C=3")));
        assertEquals(0, EventStreamingExample.total(List.of()));
    }

    /** Committing with no recording running is allowed and cheap (nothing is recorded). */
    @Test
    void emitWithoutRecordingIsHarmless() {
        EventStreamingExample.emit(new Order("X", 9));
    }

    /** The @Name annotation defines the event type name consumers subscribe to. */
    @Test
    void eventTypeName() {
        assertEquals(EventStreamingExample.ORDER_EVENT, EventType.getEventType(EventStreamingExample.OrderPlaced.class).getName());
        assertEquals(EventStreamingExample.ORDER_EVENT, EventStreamingExample.OrderPlaced.class.getAnnotation(Name.class).value());
    }
}
