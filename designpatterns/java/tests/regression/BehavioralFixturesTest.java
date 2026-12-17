package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import behavioral.command.AppendCommand;
import behavioral.command.CommandHistory;
import behavioral.command.DeleteCommand;
import behavioral.command.TextEditor;
import behavioral.observer.EventBus;
import behavioral.observer.Subscriber;
import behavioral.state.InvalidTransitionException;
import behavioral.state.Order;
import behavioral.state.OrderStatus;
import behavioral.strategy.PricingStrategies;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

/**
 * strategy.json, observer.json, command.json and state.json.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehavioralFixturesTest {

    private static Stream<JsonNode> cases(String fixture) {
        return StreamSupport.stream(Fixtures.load(fixture).get("cases").spliterator(), false);
    }

    @TestFactory
    Stream<DynamicTest> strategy() {
        return cases("strategy").map(c -> DynamicTest.dynamicTest(
                c.get("strategy").asText() + " " + c.get("params") + " " + c.get("unit_price_cents") + "x"
                        + c.get("quantity"),
                () -> assertEquals(c.get("expected_cents").asLong(),
                        PricingStrategies.fromName(c.get("strategy").asText(), Fixtures.ints(c.get("params")))
                                .totalCents(c.get("unit_price_cents").asLong(), c.get("quantity").asInt()))));
    }

    @TestFactory
    Stream<DynamicTest> observer() {
        return cases("observer").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            EventBus<String> bus = new EventBus<>();
            List<String> delivered = new ArrayList<>();
            // One subscriber object per name, so "subscribe a twice" really is the same subscriber.
            Map<String, Subscriber<String>> byName = new HashMap<>();
            for (JsonNode op : c.get("ops")) {
                String kind = op.get(0).asText();
                switch (kind) {
                    case "subscribe" -> bus.subscribe(subscriber(byName, op.get(1).asText(), delivered), op.get(2).asText());
                    case "unsubscribe" -> bus.unsubscribe(subscriber(byName, op.get(1).asText(), delivered), op.get(2).asText());
                    case "publish" -> bus.publish(op.get(1).asText(), op.get(2).asText());
                    default -> throw new IllegalArgumentException("unknown op " + kind);
                }
            }
            assertEquals(Fixtures.strings(c.get("expected")), delivered);
        }));
    }

    private static Subscriber<String> subscriber(Map<String, Subscriber<String>> byName, String name,
                                                 List<String> delivered) {
        return byName.computeIfAbsent(name, n -> (topic, msg) -> delivered.add(n + ":" + msg));
    }

    @TestFactory
    Stream<DynamicTest> command() {
        return cases("command").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            TextEditor editor = new TextEditor();
            CommandHistory history = new CommandHistory();
            List<String> after = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                switch (op.get(0).asText()) {
                    case "append" -> history.execute(new AppendCommand(editor, op.get(1).asText()));
                    case "delete" -> history.execute(new DeleteCommand(editor, op.get(1).asInt()));
                    case "undo" -> history.undo();
                    case "redo" -> history.redo();
                    default -> throw new IllegalArgumentException("unknown op " + op);
                }
                after.add(editor.text());
            }
            assertEquals(Fixtures.strings(c.get("expected")), after);
        }));
    }

    @TestFactory
    Stream<DynamicTest> state() {
        JsonNode fixture = Fixtures.load("state");
        assertEquals(fixture.get("initial_state").asText(), new Order("probe").status().name());
        return cases("state").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Order order = new Order("o1");
            List<String> results = new ArrayList<>();
            for (String event : Fixtures.strings(c.get("events"))) {
                OrderStatus before = order.status();
                try {
                    results.add(order.handle(event).name());
                } catch (InvalidTransitionException e) {
                    results.add(Fixtures.ERROR);
                    assertEquals(before, order.status(), "a rejected event must not change the state");
                }
            }
            assertEquals(Fixtures.strings(c.get("expected")), results);
        }));
    }
}
