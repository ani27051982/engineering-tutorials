package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.jfr.FlightRecorderExample;
import java.util.List;
import jdk.jfr.EventType;
import jdk.jfr.FlightRecorder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link FlightRecorderExample}: custom events are recorded and read back.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FlightRecorderExampleTest {

    /** Every committed event appears once, with its fields (amounts follow input order, output is sorted). */
    @Test
    void recordsEveryOrder() {
        assertEquals(List.of("A=1250", "B=1000"), FlightRecorderExample.recordOrders(List.of("B", "A")));
    }

    /** No orders, no events. */
    @Test
    void emptyRecording() {
        assertEquals(List.of(), FlightRecorderExample.recordOrders(List.of()));
    }

    /** The event type is registered under the name given by @Name, with its label. */
    @Test
    void eventTypeMetadata() {
        FlightRecorderExample.recordOrders(List.of("X")); // makes sure the class is registered
        EventType type = EventType.getEventType(FlightRecorderExample.OrderPlacedEvent.class);
        assertEquals("com.tutorials.java11.OrderPlaced", type.getName());
        assertEquals("Order Placed", type.getLabel());
        assertTrue(FlightRecorder.isAvailable());
    }
}
