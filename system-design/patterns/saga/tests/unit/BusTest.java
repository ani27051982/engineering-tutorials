package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The faulty message bus: drops, duplicates, delays and reordering, scripted and random.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BusTest {

    private static Message cmd(String id) {
        return Message.command(id, Kind.RESERVE_INVENTORY, id.split("/")[0], 0,
                new OrderDetails(id, "sku-1", 1, 100, null, null));
    }

    @Test
    void scriptedFaultsDropDuplicateAndDelayTheMatchingDeliveries() {
        SagaConfig c = World.quiet();
        Scheduler s = new Scheduler();
        MessageBus bus = new MessageBus(s, c, new SplittableRandom(1));
        List<String> got = new ArrayList<>();
        bus.subscribe("inventory", m -> got.add(m.id() + "@" + s.now()));
        bus.script(m -> m.id().startsWith("a/"), MessageBus.Action.DROP, 0, 1);
        bus.script(m -> m.id().startsWith("b/"), MessageBus.Action.DUPLICATE, 0, 1);
        bus.script(m -> m.id().startsWith("c/"), MessageBus.Action.DELAY, 5_000, 1);
        bus.publish("inventory", cmd("a/1"));
        bus.publish("inventory", cmd("a/2"));
        bus.publish("inventory", cmd("b/1"));
        bus.publish("inventory", cmd("c/1"));
        s.runFor(Scheduler.ms(100));
        assertEquals(List.of("a/2@1300", "b/1@1300", "b/1@1300", "c/1@6300"), got);
        assertEquals(1, bus.dropped());
        assertEquals(1, bus.duplicated());
        assertEquals(4, bus.delivered());
    }

    @Test
    void randomDelaysReorderMessagesAndRatesAreRoughlyAsConfigured() {
        SagaConfig c = SagaConfig.defaults();
        c.drop = 0.05;
        c.duplicate = 0.10;
        Scheduler s = new Scheduler();
        MessageBus bus = new MessageBus(s, c, new SplittableRandom(3));
        List<Integer> order = new ArrayList<>();
        bus.subscribe("inventory", m -> order.add(Integer.parseInt(m.id().split("/")[1])));
        for (int i = 0; i < 10_000; i++) {
            bus.publish("inventory", cmd("x/" + i));
        }
        s.runFor(Scheduler.ms(1_000));
        assertTrue(bus.dropped() > 400 && bus.dropped() < 600, "dropped " + bus.dropped());
        assertTrue(bus.duplicated() > 800 && bus.duplicated() < 1_100, "duplicated " + bus.duplicated());
        int inversions = 0;
        for (int i = 1; i < order.size(); i++) {
            if (order.get(i) < order.get(i - 1)) {
                inversions++;
            }
        }
        assertTrue(inversions > 1_000, "expected reordering, inversions " + inversions);
    }

    @Test
    void theSameSeedGivesTheSameDeliveries() {
        assertEquals(trace(5), trace(5));
    }

    private static List<String> trace(long seed) {
        SagaConfig c = SagaConfig.defaults();
        c.drop = 0.1;
        c.duplicate = 0.1;
        Scheduler s = new Scheduler();
        MessageBus bus = new MessageBus(s, c, new SplittableRandom(seed));
        List<String> got = new ArrayList<>();
        bus.subscribe("inventory", m -> got.add(m.id() + "@" + s.now()));
        for (int i = 0; i < 200; i++) {
            bus.publish("inventory", cmd("x/" + i));
        }
        s.runFor(Scheduler.ms(1_000));
        return got;
    }
}
